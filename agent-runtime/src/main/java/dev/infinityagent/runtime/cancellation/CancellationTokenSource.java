package dev.infinityagent.runtime.cancellation;

import dev.infinityagent.domain.cancellation.CancellationSignal;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 实现可被多个执行单元共同观察的任务级取消令牌。
 */
public final class CancellationTokenSource implements CancellationSignal {
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicReference<TaskAbortReason> reason = new AtomicReference<>();
    /**
     * 原子地写入取消原因，并通知所有观察者。
     */
    public boolean cancel(TaskAbortReason abortReason) {
        Objects.requireNonNull(abortReason, "abortReason must not be null");
        if (!cancelled.compareAndSet(false, true)) {
            return false;
        }
        reason.set(abortReason);
        return true;
    }
    /**
     * 判断是否已经收到协作式取消请求。
     */
    @Override
    public boolean isCancellationRequested() {
        return cancelled.get();
    }
    /**
     * 获取已经记录的任务中断原因。
     */
    public Optional<TaskAbortReason> reason() {
        return Optional.ofNullable(reason.get());
    }
}
