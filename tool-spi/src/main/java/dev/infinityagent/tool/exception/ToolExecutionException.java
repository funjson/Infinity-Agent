package dev.infinityagent.tool.exception;

import dev.infinityagent.tool.execution.ToolResult;
import java.util.Objects;

/**
 * 表示工具实现主动报告的标准化执行异常。
 */
public final class ToolExecutionException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final ToolFailureKind kind;
    private final String errorCode;
    /**
     * 创建不包含底层原因的标准化工具执行异常。
     */
    public ToolExecutionException(ToolFailureKind kind, String errorCode, String message) {
        this(kind, errorCode, message, null);
    }
    /**
     * 创建包含底层原因的标准化工具执行异常。
     */
    public ToolExecutionException(
            ToolFailureKind kind,
            String errorCode,
            String message,
            Throwable cause
    ) {
        super(message, cause);
        this.kind = Objects.requireNonNull(kind, "kind must not be null");
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode must not be null");
    }
    /**
     * 返回稳定的类型或错误分类。
     */
    public ToolFailureKind kind() {
        return kind;
    }
    /**
     * 返回工具失败的稳定错误码。
     */
    public String errorCode() {
        return errorCode;
    }
}
