package dev.infinityagent.domain.cancellation;

/**
 * 表示一个可解除的取消回调注册。
 *
 * <p>阻塞 I/O 可以注册关闭底层资源的回调，使任务取消不必等待下一次轮询。调用
 * {@link #close()} 只解除尚未触发的回调，不会改变取消信号本身。</p>
 */
@FunctionalInterface
public interface CancellationRegistration extends AutoCloseable {
    /** 不需要解除任何回调的空注册。 */
    CancellationRegistration NONE = () -> { };

    /**
     * 解除尚未触发的取消回调。
     */
    @Override
    void close();
}
