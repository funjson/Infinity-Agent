
package dev.infinityagent.workspace.path;

import dev.infinityagent.workspace.model.WorkspaceDescriptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 把模型提供的相对路径解析为工作区内不经过符号链接的可信路径。
 */
public final class WorkspacePathResolver {
    private final WorkspacePathPolicy policy;

    /**
     * 创建使用默认敏感路径规则的安全解析器。
     */
    public WorkspacePathResolver() {
        this(new WorkspacePathPolicy());
    }

    /**
     * 创建使用指定敏感路径规则的安全解析器。
     *
     * @param policy 敏感路径策略
     */
    public WorkspacePathResolver(WorkspacePathPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy 不能为空");
    }

    /**
     * 解析必须存在的普通文件，并拒绝越界、符号链接和敏感文件。
     *
     * @param workspace 工作区描述
     * @param input 模型提供的相对路径
     * @return 工作区内真实文件路径
     */
    public Path resolveFile(WorkspaceDescriptor workspace, String input) {
        Path candidate = resolveExisting(workspace, input);
        if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.NOT_A_FILE,
                    "目标不是普通文件：" + safeInput(input)
            );
        }
        return candidate;
    }

    /**
     * 解析必须存在的目录，并拒绝越界、符号链接和敏感目录。
     *
     * @param workspace 工作区描述
     * @param input 模型提供的相对路径
     * @return 工作区内真实目录路径
     */
    public Path resolveDirectory(WorkspaceDescriptor workspace, String input) {
        Path candidate = resolveExisting(workspace, input);
        if (!Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.NOT_A_DIRECTORY,
                    "目标不是目录：" + safeInput(input)
            );
        }
        return candidate;
    }

    /**
     * 校验 Git 路径参数但允许最终文件已经删除。
     *
     * <p>该方法仍会拒绝绝对路径、父目录跳转、敏感路径和已有祖先符号链接，返回值始终
     * 相对于当前工作目录，可安全作为固定 Git 命令的路径参数。</p>
     *
     * @param workspace 工作区描述
     * @param input 模型提供的相对路径
     * @return 使用正斜杠的安全 Git 路径参数
     */
    public String validateGitPath(WorkspaceDescriptor workspace, String input) {
        Objects.requireNonNull(workspace, "workspace 不能为空");
        Path relative = validateRelative(input);
        Path candidate = workspace.currentDirectory().resolve(relative).normalize();
        validateBoundaryAndPolicy(workspace, candidate);
        rejectExistingSymbolicSegments(workspace.root(), candidate);
        return relative.toString().replace('\\', '/');
    }

    /**
     * 判断 Git 或遍历结果中的相对路径是否命中安全拒绝规则。
     *
     * @param workspace 工作区描述
     * @param relativePath 相对于当前工作目录的路径
     * @return 应拒绝时返回 {@code true}
     */
    public boolean isDeniedRelative(WorkspaceDescriptor workspace, String relativePath) {
        try {
            Path relative = validateRelative(relativePath);
            Path candidate = workspace.currentDirectory().resolve(relative).normalize();
            validateBoundaryAndPolicy(workspace, candidate);
            return false;
        } catch (WorkspaceAccessException denied) {
            return true;
        }
    }

    /**
     * 把真实路径转换为不泄露宿主机目录的工作区相对路径。
     *
     * @param workspace 工作区描述
     * @param path 工作区内真实路径
     * @return 使用正斜杠的相对路径
     */
    public String toRelativeDisplay(WorkspaceDescriptor workspace, Path path) {
        Objects.requireNonNull(workspace, "workspace 不能为空");
        Objects.requireNonNull(path, "path 不能为空");
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(workspace.root())) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.PATH_OUTSIDE_WORKSPACE,
                    "路径超出工作区边界"
            );
        }
        String value = workspace.root().relativize(normalized).toString().replace('\\', '/');
        return value.isBlank() ? "." : value;
    }

    /**
     * 把真实路径转换为当前工作目录相对路径，保证工具输出可以直接作为后续工具输入。
     *
     * <p>文件工具只允许访问当前工作目录子树，因此这里不生成包含 {@code ..} 的路径。
     * 项目指令来源仍使用 {@link #toRelativeDisplay(WorkspaceDescriptor, Path)} 展示工作区
     * 根目录相对位置。</p>
     *
     * @param workspace 工作区描述
     * @param path 当前工作目录子树内路径
     * @return 使用正斜杠的工具相对路径
     */
    public String toToolRelativeDisplay(WorkspaceDescriptor workspace, Path path) {
        Objects.requireNonNull(workspace, "workspace 不能为空");
        Objects.requireNonNull(path, "path 不能为空");
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(workspace.currentDirectory())) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.PATH_OUTSIDE_WORKSPACE,
                    "路径超出当前工作目录边界"
            );
        }
        String value = workspace.currentDirectory()
                .relativize(normalized)
                .toString()
                .replace('\\', '/');
        return value.isBlank() ? "." : value;
    }

    /**
     * 判断遍历过程中发现的路径是否应被安全策略跳过。
     *
     * @param workspace 工作区描述
     * @param path 工作区内路径
     * @return 应跳过时返回 {@code true}
     */
    public boolean isDenied(WorkspaceDescriptor workspace, Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(workspace.root())) {
            return true;
        }
        return policy.isDenied(workspace.root().relativize(normalized));
    }

    /**
     * 执行共享的相对路径、边界、敏感路径和符号链接校验。
     */
    private Path resolveExisting(WorkspaceDescriptor workspace, String input) {
        Objects.requireNonNull(workspace, "workspace 不能为空");
        Path relative = validateRelative(input);
        Path candidate = workspace.currentDirectory().resolve(relative).normalize();
        validateBoundaryAndPolicy(workspace, candidate);
        rejectExistingSymbolicSegments(workspace.root(), candidate);
        if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.PATH_NOT_FOUND,
                    "路径不存在：" + safeInput(input)
            );
        }
        try {
            Path real = candidate.toRealPath();
            if (!real.startsWith(workspace.root())) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.PATH_OUTSIDE_WORKSPACE,
                        "路径真实位置超出工作区边界"
                );
            }
            return real;
        } catch (IOException failure) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.IO_ERROR,
                    "解析路径失败：" + failure.getClass().getSimpleName(),
                    failure
            );
        }
    }

    /**
     * 校验规范化候选路径仍在工作区内并且未命中敏感规则。
     */
    private void validateBoundaryAndPolicy(WorkspaceDescriptor workspace, Path candidate) {
        if (!candidate.startsWith(workspace.root())) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.PATH_OUTSIDE_WORKSPACE,
                    "路径超出工作区边界"
            );
        }
        Path rootRelative = workspace.root().relativize(candidate);
        if (policy.isDenied(rootRelative)) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.SENSITIVE_PATH_DENIED,
                    "路径命中敏感文件规则：" + rootRelative.toString().replace('\\', '/')
            );
        }
    }

    /**
     * 校验模型路径为不包含父目录跳转的相对路径。
     */
    private static Path validateRelative(String input) {
        String value = input == null || input.isBlank() ? "." : input.trim();
        Path path;
        try {
            path = Path.of(value);
        } catch (RuntimeException invalidPath) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.PATH_OUTSIDE_WORKSPACE,
                    "路径格式非法",
                    invalidPath
            );
        }
        if (path.isAbsolute()) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.ABSOLUTE_PATH_DENIED,
                    "不允许访问绝对路径"
            );
        }
        for (Path segment : path) {
            if ("..".equals(segment.toString())) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.PARENT_TRAVERSAL_DENIED,
                        "不允许使用父目录跳转"
                );
            }
        }
        return path.normalize();
    }

    /**
     * 逐段拒绝已存在的符号链接，防止链接目标逃逸到工作区外部。
     */
    private static void rejectExistingSymbolicSegments(Path root, Path candidate) {
        Path cursor = root;
        for (Path segment : root.relativize(candidate)) {
            cursor = cursor.resolve(segment);
            if (Files.isSymbolicLink(cursor)) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.SYMBOLIC_LINK_DENIED,
                        "路径不能经过符号链接：" + segment
                );
            }
            if (!Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                break;
            }
        }
    }

    /**
     * 规范化模型输入以生成不包含宿主机绝对路径的错误说明。
     */
    private static String safeInput(String input) {
        return input == null || input.isBlank() ? "." : input.trim().replace('\\', '/');
    }
}
