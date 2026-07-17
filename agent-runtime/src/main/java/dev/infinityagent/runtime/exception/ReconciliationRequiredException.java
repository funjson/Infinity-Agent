package dev.infinityagent.runtime.exception;

/**
 * 表示外部副作用终态无法确认，需要人工对账后继续。
 */
public final class ReconciliationRequiredException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /**
     * 创建需要人工确认外部副作用后才能继续的对账异常。
     */
    public ReconciliationRequiredException(String message) {
        super(message);
    }
}
