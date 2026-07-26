package dev.infinityagent.execution;

import dev.infinityagent.execution.model.ExecutionFailureKind;

import java.io.Serial;
import java.util.Objects;

/**
 * 表示执行网关在取得确定 ExecutionResult 前发生的协议或传输失败。
 */
public final class ExecutionGatewayException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    private final ExecutionFailureKind failureKind;
    private final String failureCode;

    /**
     * 创建不包含底层原因的网关异常。
     */
    public ExecutionGatewayException(
            ExecutionFailureKind failureKind,
            String failureCode,
            String message
    ) {
        this(failureKind, failureCode, message, null);
    }

    /**
     * 创建包含底层原因的网关异常；调用方不得把第三方异常正文写入日志。
     */
    public ExecutionGatewayException(
            ExecutionFailureKind failureKind,
            String failureCode,
            String message,
            Throwable cause
    ) {
        super(message, cause);
        this.failureKind = Objects.requireNonNull(failureKind, "failureKind 不能为空");
        this.failureCode = Objects.requireNonNull(failureCode, "failureCode 不能为空");
    }

    /** @return 稳定失败分类 */
    public ExecutionFailureKind failureKind() {
        return failureKind;
    }

    /** @return 稳定失败代码 */
    public String failureCode() {
        return failureCode;
    }
}
