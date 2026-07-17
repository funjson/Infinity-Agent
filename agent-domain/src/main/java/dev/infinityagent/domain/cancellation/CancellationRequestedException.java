package dev.infinityagent.domain.cancellation;

/**
 * 表示当前执行单元已经观察到取消请求并主动退出。
 */
public final class CancellationRequestedException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /**
     * 创建用于快速退出协作式取消路径的无状态异常。
     */
    public CancellationRequestedException() {
        super("Execution was cancelled");
    }
}
