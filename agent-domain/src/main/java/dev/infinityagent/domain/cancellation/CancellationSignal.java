package dev.infinityagent.domain.cancellation;

/**
 * 定义模型调用和工具执行共同观察的协作式取消信号。
 */
@FunctionalInterface
public interface CancellationSignal {

    CancellationSignal NONE = () -> false;

    /**
     * 判断是否已经收到协作式取消请求。
     */
    boolean isCancellationRequested();

    /**
     * 检查协作式取消标记和当前线程中断状态；任一条件成立时立即抛出取消异常。
     */
    default void throwIfCancellationRequested() {
        if (isCancellationRequested() || Thread.currentThread().isInterrupted()) {
            throw new CancellationRequestedException();
        }
    }
}
