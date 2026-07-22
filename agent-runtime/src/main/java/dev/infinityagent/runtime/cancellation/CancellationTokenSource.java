package dev.infinityagent.runtime.cancellation;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.cancellation.CancellationRegistration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 实现可被多个执行单元共同观察的任务级取消令牌。
 */
public final class CancellationTokenSource implements CancellationSignal {
    private final Object monitor = new Object();
    private final AtomicLong callbackSequence = new AtomicLong();
    private final Map<Long, Runnable> callbacks = new LinkedHashMap<>();
    private volatile boolean cancelled;
    private volatile TaskAbortReason reason;
    /**
     * 原子地写入取消原因，并通知所有观察者。
     */
    public boolean cancel(TaskAbortReason abortReason) {
        Objects.requireNonNull(abortReason, "abortReason must not be null");
        List<Runnable> pendingCallbacks;
        synchronized (monitor) {
            if (cancelled) {
                return false;
            }
            // 先发布取消原因，再设置 volatile 标记；观察到 cancelled=true 的线程必然可见原因。
            reason = abortReason;
            cancelled = true;
            pendingCallbacks = new ArrayList<>(callbacks.values());
            callbacks.clear();
        }
        for (Runnable callback : pendingCallbacks) {
            runCancellationCallback(callback);
        }
        return true;
    }
    /**
     * 判断是否已经收到协作式取消请求。
     */
    @Override
    public boolean isCancellationRequested() {
        return cancelled;
    }

    /**
     * 注册取消时的资源释放动作，并处理注册与取消同时发生的竞争。
     */
    @Override
    public CancellationRegistration onCancellation(Runnable action) {
        Objects.requireNonNull(action, "action must not be null");
        long registrationId;
        synchronized (monitor) {
            if (cancelled) {
                registrationId = -1;
            } else {
                registrationId = callbackSequence.incrementAndGet();
                callbacks.put(registrationId, action);
            }
        }
        if (registrationId < 0) {
            runCancellationCallback(action);
            return CancellationRegistration.NONE;
        }
        long capturedId = registrationId;
        return () -> {
            synchronized (monitor) {
                callbacks.remove(capturedId);
            }
        };
    }
    /**
     * 获取已经记录的任务中断原因。
     */
    public Optional<TaskAbortReason> reason() {
        return Optional.ofNullable(reason);
    }

    /**
     * 隔离资源关闭动作异常，确保一个失败回调不会阻断其余流或工具的取消传播。
     *
     * <p>回调在发起取消的线程上依次执行，因此 SPI 要求回调只做快速、非阻塞的
     * 取消通知。宽限期等待和强制终止不能放在该回调中。</p>
     */
    private static void runCancellationCallback(Runnable callback) {
        try {
            callback.run();
        } catch (RuntimeException ignored) {
            // 回调只负责资源释放且必须幂等；具体资源拥有者会在等待路径观察最终失败。
        }
    }
}
