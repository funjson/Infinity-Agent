
package dev.infinityagent.workspace.path;

import java.util.Objects;

/**
 * 表示工作区安全边界或文件读取校验失败。
 */
public final class WorkspaceAccessException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final WorkspaceAccessFailure failure;

    /**
     * 创建不包含底层异常的工作区访问失败。
     *
     * @param failure 稳定失败类型
     * @param message 可安全返回给模型的中文说明
     */
    public WorkspaceAccessException(WorkspaceAccessFailure failure, String message) {
        super(message);
        this.failure = Objects.requireNonNull(failure, "failure 不能为空");
    }

    /**
     * 创建包含底层输入输出异常的工作区访问失败。
     *
     * @param failure 稳定失败类型
     * @param message 可安全返回给模型的中文说明
     * @param cause 底层异常
     */
    public WorkspaceAccessException(
            WorkspaceAccessFailure failure,
            String message,
            Throwable cause
    ) {
        super(message, cause);
        this.failure = Objects.requireNonNull(failure, "failure 不能为空");
    }

    /**
     * 返回可用于工具错误码映射的稳定失败类型。
     *
     * @return 工作区访问失败类型
     */
    public WorkspaceAccessFailure failure() {
        return failure;
    }
}
