package dev.infinityagent.controlplane.config;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 在虚拟线程执行器前增加固定并发许可，避免记忆批次无界占用供应商和宿主资源。
 */
final class BoundedMemoryExecutor extends AbstractExecutorService {
    private final ExecutorService delegate;
    private final Semaphore permits;

    /** 创建带并发上限的执行器视图。 */
    BoundedMemoryExecutor(ExecutorService delegate, int maximumConcurrency) {
        this.delegate = Objects.requireNonNull(delegate, "delegate 不能为空");
        if (maximumConcurrency < 1) {
            throw new IllegalArgumentException("maximumConcurrency 必须为正数");
        }
        this.permits = new Semaphore(maximumConcurrency);
    }

    /** 在获得许可后提交任务，并在任务结束时释放许可。 */
    @Override
    public void execute(Runnable command) {
        Objects.requireNonNull(command, "command 不能为空");
        try {
            permits.acquire();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待记忆并发许可时被中断", interrupted);
        }
        try {
            delegate.execute(() -> {
                try {
                    command.run();
                } finally {
                    permits.release();
                }
            });
        } catch (RuntimeException rejected) {
            permits.release();
            throw rejected;
        }
    }

    /** 关闭由 Spring 拥有的底层执行器。 */
    @Override
    public void shutdown() {
        delegate.shutdown();
    }

    /** 尝试停止任务并返回尚未开始的任务。 */
    @Override
    public List<Runnable> shutdownNow() {
        return delegate.shutdownNow();
    }

    /** 返回底层执行器是否已经关闭。 */
    @Override
    public boolean isShutdown() {
        return delegate.isShutdown();
    }

    /** 返回底层执行器是否已经终止。 */
    @Override
    public boolean isTerminated() {
        return delegate.isTerminated();
    }

    /** 等待底层执行器终止。 */
    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        return delegate.awaitTermination(timeout, unit);
    }
}
