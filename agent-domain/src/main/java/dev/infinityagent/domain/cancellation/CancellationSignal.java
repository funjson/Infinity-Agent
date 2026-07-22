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
     * 注册取消发生时执行的资源释放动作。
     *
     * <p>基础实现只在信号已经取消时立即执行动作。可变令牌应覆盖该方法，确保注册与
     * 取消并发时已注册动作只被触发一次。由于资源还会在正常收口路径关闭，动作本身
     * 仍然必须幂等、快速且不得包含业务副作用。回调不能等待远程任务完成；它只负责
     * 发出关闭或取消请求，实际资源收口由拥有者调用栈继续完成。</p>
     *
     * @param action 关闭流、Socket 或进程等待等资源释放动作
     * @return 可解除的回调注册
     */
    default CancellationRegistration onCancellation(Runnable action) {
        java.util.Objects.requireNonNull(action, "action 不能为空");
        if (isCancellationRequested()) {
            action.run();
        }
        return CancellationRegistration.NONE;
    }

    /**
     * 检查协作式取消标记和当前线程中断状态；任一条件成立时立即抛出取消异常。
     */
    default void throwIfCancellationRequested() {
        if (isCancellationRequested() || Thread.currentThread().isInterrupted()) {
            throw new CancellationRequestedException();
        }
    }
}
