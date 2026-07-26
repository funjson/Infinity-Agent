package dev.infinityagent.workspace.model;

import dev.infinityagent.workspace.path.WorkspaceAccessException;
import dev.infinityagent.workspace.path.WorkspaceAccessFailure;
import dev.infinityagent.workspace.path.WorkspacePathPolicy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 保存管理员登记的工作区，并把 Thread 的相对工作目录解析为可信描述对象。
 */
public final class WorkspaceRegistry {
    private final Map<String, WorkspaceDefinition> definitions;
    private final Set<String> configuredIds;
    private final WorkspacePathPolicy pathPolicy;

    /**
     * 创建工作区注册表，并拒绝重复标识。
     *
     * @param definitions 工作区定义集合
     */
    public WorkspaceRegistry(Collection<WorkspaceDefinition> definitions) {
        this(definitions, new WorkspacePathPolicy());
    }

    /**
     * 创建使用指定敏感路径策略的工作区注册表。
     *
     * @param definitions 工作区定义集合
     * @param pathPolicy 工作目录敏感路径策略
     */
    public WorkspaceRegistry(
            Collection<WorkspaceDefinition> definitions,
            WorkspacePathPolicy pathPolicy
    ) {
        Objects.requireNonNull(definitions, "definitions 不能为空");
        this.pathPolicy = Objects.requireNonNull(pathPolicy, "pathPolicy 不能为空");
        Map<String, WorkspaceDefinition> values = new LinkedHashMap<>();
        for (WorkspaceDefinition definition : definitions) {
            WorkspaceDefinition previous = values.put(definition.workspaceId(), definition);
            if (previous != null) {
                throw new IllegalArgumentException("重复的工作区标识：" + definition.workspaceId());
            }
        }
        if (values.isEmpty()) {
            throw new IllegalArgumentException("至少需要登记一个工作区");
        }
        this.definitions = new ConcurrentHashMap<>(values);
        this.configuredIds = Set.copyOf(values.keySet());
    }

    /**
     * 判断指定工作区是否已经由控制面登记。
     *
     * @param workspaceId 工作区标识
     * @return 已登记时返回 {@code true}
     */
    public boolean contains(String workspaceId) {
        return definitions.containsKey(workspaceId);
    }

    /**
     * 返回登记工作区的不可变映射，用于控制面状态查询。
     *
     * @return 工作区定义映射
     */
    public Map<String, WorkspaceDefinition> definitions() {
        return Map.copyOf(definitions);
    }

    /**
     * 登记由受信任控制面创建的临时工作区。
     *
     * <p>该入口只供 Worktree 供应器使用，模型不能提供根路径。相同标识和定义重复登记
     * 保持幂等，不同定义不能覆盖既有安全边界。</p>
     *
     * @param definition 已完成真实目录校验的工作区定义
     */
    public void registerEphemeral(WorkspaceDefinition definition) {
        Objects.requireNonNull(definition, "definition 不能为空");
        definitions.compute(definition.workspaceId(), (id, existing) -> {
            if (existing == null || existing.equals(definition)) {
                return definition;
            }
            throw new IllegalStateException("临时工作区标识已经绑定其他路径");
        });
    }

    /**
     * 移除创建失败且尚未绑定 Thread 的临时工作区定义。
     *
     * @param workspaceId 临时工作区标识
     */
    public void unregisterEphemeral(String workspaceId) {
        if (configuredIds.contains(workspaceId)) {
            throw new IllegalArgumentException("不能移除管理员静态登记的工作区");
        }
        definitions.remove(workspaceId);
    }

    /**
     * 解析指定工作区和可选工作目录，并拒绝越界、符号链接或不存在的目录。
     *
     * @param workspaceId 工作区标识
     * @param workingDirectory 相对工作目录；为空时使用工作区默认值
     * @return 可信工作区描述
     */
    public WorkspaceDescriptor resolve(String workspaceId, String workingDirectory) {
        WorkspaceDefinition definition = definitions.get(workspaceId);
        if (definition == null) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.UNKNOWN_WORKSPACE,
                    "未登记的工作区：" + workspaceId
            );
        }
        String relative = workingDirectory == null || workingDirectory.isBlank()
                ? definition.defaultWorkingDirectory()
                : workingDirectory.trim();
        Path relativePath = validateRelativePath(relative);
        try {
            Path root = definition.root().toRealPath();
            Path candidate = root.resolve(relativePath).normalize();
            if (!candidate.startsWith(root)) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.PATH_OUTSIDE_WORKSPACE,
                        "工作目录超出工作区边界"
                );
            }
            Path rootRelative = root.relativize(candidate);
            if (!rootRelative.toString().isBlank() && pathPolicy.isDenied(rootRelative)) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.SENSITIVE_PATH_DENIED,
                        "工作目录命中敏感路径规则"
                );
            }
            rejectSymbolicSegments(root, candidate);
            if (!Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.NOT_A_DIRECTORY,
                        "工作目录不存在或不是目录：" + relative
                );
            }
            Path real = candidate.toRealPath();
            if (!real.startsWith(root)) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.PATH_OUTSIDE_WORKSPACE,
                        "工作目录真实路径超出工作区边界"
                );
            }
            String normalizedRelative = root.equals(real)
                    ? "."
                    : root.relativize(real).toString().replace('\\', '/');
            return new WorkspaceDescriptor(definition.workspaceId(), root, real, normalizedRelative);
        } catch (IOException failure) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.IO_ERROR,
                    "解析工作区失败：" + failure.getClass().getSimpleName(),
                    failure
            );
        }
    }

    /**
     * 校验输入路径为不包含父目录跳转的相对路径。
     */
    private static Path validateRelativePath(String value) {
        Path path = Path.of(value);
        if (path.isAbsolute()) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.ABSOLUTE_PATH_DENIED,
                    "工作目录必须使用相对路径"
            );
        }
        for (Path segment : path) {
            if ("..".equals(segment.toString())) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.PARENT_TRAVERSAL_DENIED,
                        "工作目录不能包含父目录跳转"
                );
            }
        }
        return path.normalize();
    }

    /**
     * 逐段检查路径，禁止通过符号链接改变工作目录的真实边界。
     */
    private static void rejectSymbolicSegments(Path root, Path candidate) {
        Path cursor = root;
        for (Path segment : root.relativize(candidate)) {
            cursor = cursor.resolve(segment);
            if (Files.isSymbolicLink(cursor)) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.SYMBOLIC_LINK_DENIED,
                        "工作目录不能经过符号链接：" + segment
                );
            }
        }
    }
}
