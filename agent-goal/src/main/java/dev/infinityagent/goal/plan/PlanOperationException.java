package dev.infinityagent.goal.plan;

import java.util.Objects;

/**
 * 表示可预期的 Plan 更新拒绝，并携带稳定错误码。
 */
public final class PlanOperationException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final PlanErrorCode errorCode;

    /**
     * 使用安全说明创建 Plan 领域异常。
     *
     * @param errorCode 稳定错误码
     * @param message 不包含 Prompt 或工具原始参数的说明
     */
    public PlanOperationException(PlanErrorCode errorCode, String message) {
        super(message);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode must not be null");
    }

    /**
     * 返回稳定错误码。
     *
     * @return Plan 错误码
     */
    public PlanErrorCode errorCode() {
        return errorCode;
    }
}
