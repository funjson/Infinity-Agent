package dev.infinityagent.runtime.tool;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.tool.definition.ToolParallelism;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * 与 Codex 并行语义对齐的工具准入栅栏。
 *
 * <p>并行安全工具共享读锁；排他工具获取写锁，因此不能与同一采样步骤中的任何其他
 * 工具重叠执行。公平锁避免连续只读调用长期饿死排他写操作。</p>
 */
final class ToolExecutionGate {
    /** 公平读写锁，用于实现并行安全与排他工具的准入顺序。 */
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);

    /**
     * 可取消地取得与工具并行声明匹配的执行许可。
     *
     * @param parallelism 工具并行策略
     * @param cancellationSignal 协作式取消信号
     * @return 必须关闭的执行许可
     */
    Permit acquire(ToolParallelism parallelism, CancellationSignal cancellationSignal) {
        // 读写锁直接表达工具并行契约：并行安全工具之间可以重叠，任何排他工具
        // 都会等待已有读/写许可释放，并阻止后续工具跨越该屏障。
        Lock selected = parallelism == ToolParallelism.PARALLEL_SAFE
                ? lock.readLock()
                : lock.writeLock();
        while (true) {
            cancellationSignal.throwIfCancellationRequested();
            try {
                if (selected.tryLock(100, TimeUnit.MILLISECONDS)) {
                    return selected::unlock;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                cancellationSignal.throwIfCancellationRequested();
                throw new IllegalStateException("tool admission interrupted", interrupted);
            }
        }
    }

    /**
     * 表示一次工具准入许可，关闭时必须释放底层读锁或写锁。
     */
    @FunctionalInterface
    interface Permit extends AutoCloseable {
        /**
         * 释放当前工具持有的并行或排他许可。
         */
        @Override
        void close();
    }
}
