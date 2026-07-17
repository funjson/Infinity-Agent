package dev.infinityagent.runtime.exception;

/**
 * 表示工具执行破坏了 Runtime 不变量，当前任务必须失败。
 */
public final class FatalToolExecutionException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /**
     * 创建不包含底层原因的致命工具异常。
     */
    public FatalToolExecutionException(String message) {
        super(message);
    }
    /**
     * 创建包含底层原因的致命工具异常，供 Harness 统一终结任务。
     */
    public FatalToolExecutionException(String message, Throwable cause) {
        super(message, cause);
    }
}
