package dev.infinityagent.tools.execution.patch;

import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import dev.infinityagent.workspace.path.WorkspaceAccessException;
import dev.infinityagent.workspace.path.WorkspaceAccessFailure;
import dev.infinityagent.workspace.path.WorkspacePathPolicy;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 在控制面只读解析阶段校验补丁目标路径，并拒绝越界、敏感路径和符号链接。
 *
 * <p>该检查用于在审批前计算精确权限，不代替 Worker 在写入时进行的二次校验。</p>
 */
public final class PatchPathGuard {
    private final WorkspacePathPolicy pathPolicy;

    /** 创建使用默认敏感路径规则的校验器。 */
    public PatchPathGuard() {
        this(new WorkspacePathPolicy());
    }

    /**
     * 创建使用指定规则的校验器。
     *
     * @param pathPolicy 敏感路径规则
     */
    public PatchPathGuard(WorkspacePathPolicy pathPolicy) {
        this.pathPolicy = Objects.requireNonNull(pathPolicy, "pathPolicy 不能为空");
    }

    /**
     * 解析允许不存在的补丁目标路径。
     *
     * @param workspace 可信工作区
     * @param input 模型补丁中的相对路径
     * @return 工作区内规范化路径
     */
    public Path resolve(WorkspaceDescriptor workspace, String input) {
        Objects.requireNonNull(workspace, "workspace 不能为空");
        String value = requireText(input).replace('\\', '/');
        Path relative = Path.of(value);
        if (relative.isAbsolute()) {
            throw denied(WorkspaceAccessFailure.ABSOLUTE_PATH_DENIED, "补丁路径必须是相对路径");
        }
        for (Path segment : relative) {
            if ("..".equals(segment.toString())) {
                throw denied(WorkspaceAccessFailure.PARENT_TRAVERSAL_DENIED, "补丁路径不能包含父目录跳转");
            }
        }
        Path candidate = workspace.currentDirectory().resolve(relative).normalize();
        if (!candidate.startsWith(workspace.currentDirectory())) {
            throw denied(WorkspaceAccessFailure.PATH_OUTSIDE_WORKSPACE, "补丁路径超出当前工作目录");
        }
        if (pathPolicy.isDenied(workspace.root().relativize(candidate))) {
            throw denied(WorkspaceAccessFailure.SENSITIVE_PATH_DENIED, "补丁路径命中敏感文件规则");
        }
        rejectSymbolicAncestors(workspace.currentDirectory(), candidate);
        return candidate;
    }

    /**
     * 逐段拒绝已经存在的符号链接，防止目标最终落到工作区外部。
     */
    private static void rejectSymbolicAncestors(Path root, Path candidate) {
        Path cursor = root;
        for (Path segment : root.relativize(candidate)) {
            cursor = cursor.resolve(segment);
            if (Files.isSymbolicLink(cursor)) {
                throw denied(WorkspaceAccessFailure.SYMBOLIC_LINK_DENIED, "补丁路径不能经过符号链接");
            }
            if (!Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                break;
            }
        }
    }

    /** 创建统一工作区拒绝异常。 */
    private static WorkspaceAccessException denied(WorkspaceAccessFailure failure, String message) {
        return new WorkspaceAccessException(failure, message);
    }

    /** 校验路径文本。 */
    private static String requireText(String input) {
        Objects.requireNonNull(input, "补丁路径不能为空");
        String normalized = input.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("补丁路径不能为空白");
        }
        return normalized;
    }
}
