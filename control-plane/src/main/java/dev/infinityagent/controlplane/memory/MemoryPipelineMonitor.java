package dev.infinityagent.controlplane.memory;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.memory.service.MemoryPipeline;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 使用单平台线程周期触发有租约保护的记忆流水线。
 */
public final class MemoryPipelineMonitor implements ApplicationRunner, AutoCloseable {
    private static final InfinityLogger LOGGER =
            InfinityLogger.getLogger(MemoryPipelineMonitor.class);

    private final MemoryPipeline pipeline;
    private final Duration interval;
    private final ScheduledExecutorService executor;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile ScheduledFuture<?> periodicRun;

    /** 创建后台记忆监视器。 */
    public MemoryPipelineMonitor(MemoryPipeline pipeline, Duration interval) {
        this.pipeline = Objects.requireNonNull(pipeline, "pipeline 不能为空");
        this.interval = Objects.requireNonNull(interval, "interval 不能为空");
        if (interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("interval 必须为正数");
        }
        this.executor = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("infinity-agent-memory", 0).factory()
        );
    }

    /** 启动后异步执行首次扫描，避免延长控制面启动临界路径。 */
    @Override
    public void run(ApplicationArguments arguments) {
        Objects.requireNonNull(arguments, "arguments 不能为空");
        periodicRun = executor.scheduleWithFixedDelay(
                this::runSafely,
                0,
                interval.toMillis(),
                TimeUnit.MILLISECONDS
        );
    }

    /** 捕获单次流水线失败，保证后续周期仍会运行。 */
    private void runSafely() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            pipeline.runOnce(CancellationSignal.NONE);
        } catch (RuntimeException failure) {
            LOGGER.error(
                    "infinity.agent.memory.pipeline_failed",
                    AgentLogContext.empty(),
                    failure
            );
        } finally {
            running.set(false);
        }
    }

    /** 停止后台扫描并释放平台线程。 */
    @Override
    public void close() {
        ScheduledFuture<?> current = periodicRun;
        if (current != null) {
            current.cancel(false);
        }
        executor.shutdownNow();
    }
}
