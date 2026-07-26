package dev.infinityagent.goal.service;

import java.util.Objects;

/**
 * 表示可预期的 Goal 领域拒绝，并携带不含 Prompt 或目标正文的稳定错误码。
 */
public final class GoalOperationException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final GoalErrorCode errorCode;

    /**
     * 使用安全说明创建 Goal 领域异常。
     *
     * @param errorCode 稳定错误码
     * @param message 不包含用户目标正文或其他敏感载荷的说明
     */
    public GoalOperationException(GoalErrorCode errorCode, String message) {
        super(message);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode must not be null");
    }

    /**
     * 返回稳定错误码。
     *
     * @return Goal 错误码
     */
    public GoalErrorCode errorCode() {
        return errorCode;
    }
}
