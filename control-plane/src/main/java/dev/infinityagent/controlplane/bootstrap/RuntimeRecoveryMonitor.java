package dev.infinityagent.controlplane.bootstrap;

import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.scheduler.TaskHandle;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 在控制面启动时及运行期间持续扫描租约失效任务。
 *
 * <p>Codex 本地 Runtime 通过会话历史恢复任务；Infinity Agent 额外支持 MySQL 多进程租约，
 * 因而需要周期扫描在控制面长期运行期间失效的 Lease。该组件属于明确的部署适配，
 * 不参与 Agent Turn 或 Tool Harness 的业务语义。</p>
 */
public final class RuntimeRecoveryMonitor implements ApplicationRunner, AutoCloseable {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(RuntimeRecoveryMonitor.class);

    private final AgentRuntime runtime;
    private final Duration scanInterval;
    private final ScheduledExecutorService executor;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile ScheduledFuture<?> periodicScan;

    /**
     * 创建任务恢复监视器。
     *
     * @param runtime Agent Runtime 入口
     * @param scanInterval 两次恢复扫描之间的固定延迟
     */
    public RuntimeRecoveryMonitor(AgentRuntime runtime, Duration scanInterval) {
        this.runtime = Objects.requireNonNull(runtime, "runtime 不能为空");
        this.scanInterval = requirePositive(scanInterval);
        this.executor = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("infinity-agent-recovery", 0).factory()
        );
    }

    /**
     * 启动时先执行一次同步扫描，再启动固定延迟的周期扫描。
     *
     * @param arguments Spring Boot 启动参数
     */
    @Override
    public void run(ApplicationArguments arguments) {
        Objects.requireNonNull(arguments, "arguments 不能为空");
        if (!started.compareAndSet(false, true)) {
            return;
        }
        scan("STARTUP");
        periodicScan = executor.scheduleWithFixedDelay(
                () -> scanSafely("PERIODIC"),
                scanInterval.toMillis(),
                scanInterval.toMillis(),
                TimeUnit.MILLISECONDS
        );
    }

    /**
     * 周期扫描捕获单次异常，避免定时执行器因未处理异常永久停止后续恢复。
     */
    private void scanSafely(String trigger) {
        try {
            scan(trigger);
        } catch (RuntimeException failure) {
            LOGGER.error(
                    "infinity.agent.recovery.scan_failed",
                    AgentLogContext.empty(),
                    failure
            );
        }
    }

    /**
     * 执行一次失效租约扫描并记录重新准入的任务数量。
     */
    private void scan(String trigger) {
        List<TaskHandle> recovered = runtime.recoverAbandonedTasks();
        LOGGER.info(
                "infinity.agent.recovery.scan_completed",
                AgentLogContext.empty(),
                "trigger=" + trigger + " scheduledCount=" + recovered.size()
        );
    }

    /**
     * 停止周期扫描并释放平台线程。
     */
    @Override
    public void close() {
        ScheduledFuture<?> current = periodicScan;
        if (current != null) {
            current.cancel(false);
        }
        executor.shutdownNow();
    }

    /**
     * 校验恢复扫描间隔必须严格大于零。
     */
    private static Duration requirePositive(Duration value) {
        Objects.requireNonNull(value, "scanInterval 不能为空");
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException("scanInterval 必须大于零");
        }
        return value;
    }
}
