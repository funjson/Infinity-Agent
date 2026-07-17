package dev.infinityagent.runtime.support;

import dev.infinityagent.domain.cancellation.CancellationSignal;

import java.time.Duration;

/**
 * 抽象模型重试退避期间的等待行为，便于确定性测试。
 */
@FunctionalInterface
public interface Sleeper {
    /**
     * 按指定时长等待，并持续观察取消信号。
     */
    void sleep(Duration duration, CancellationSignal cancellationSignal);

    /**
     * 创建使用真实线程休眠并持续观察取消信号的退避等待器。
     */
    static Sleeper system() {
        return (duration, signal) -> {
            long remaining = duration.toMillis();
            while (remaining > 0) {
                signal.throwIfCancellationRequested();
                long slice = Math.min(remaining, 100L);
                try {
                    Thread.sleep(slice);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    signal.throwIfCancellationRequested();
                    throw new IllegalStateException("retry sleep interrupted", interrupted);
                }
                remaining -= slice;
            }
        };
    }
}
