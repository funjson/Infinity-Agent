package dev.infinityagent.controlplane.governance;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.governance.GovernanceStore;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.store.AgentStateStore;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 把生产治理任务截止时间转换为正常 Runtime 中断请求。
 *
 * <p>该监视器不自行修改 Task 状态，也不强行删除治理租约。它只通过公开 Runtime 中断入口
 * 收口活动任务；确认任务已经进入终态后才释放配额。这样不会绕过 Tool UNKNOWN、取消宽限期
 * 和单一终态等 Harness 不变量。</p>
 */
public final class GovernanceDeadlineMonitor implements ApplicationRunner, AutoCloseable {
    private static final InfinityLogger LOGGER =
            InfinityLogger.getLogger(GovernanceDeadlineMonitor.class);
    private static final int SCAN_LIMIT = 100;
    private final GovernanceStore governanceStore;
    private final AgentStateStore stateStore;
    private final AgentRuntime runtime;
    private final Clock clock;
    private final Duration scanInterval;
    private final ScheduledExecutorService executor;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile ScheduledFuture<?> periodicScan;

    /**
     * 创建任务截止时间监视器。
     *
     * @param governanceStore 治理租约存储
     * @param stateStore Runtime 状态存储
     * @param runtime Runtime 中断入口
     * @param clock 统一时钟
     * @param scanInterval 扫描间隔
     */
    public GovernanceDeadlineMonitor(
            GovernanceStore governanceStore,
            AgentStateStore stateStore,
            AgentRuntime runtime,
            Clock clock,
            Duration scanInterval
    ) {
        this.governanceStore = Objects.requireNonNull(
                governanceStore,
                "governanceStore 不能为空"
        );
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
        this.runtime = Objects.requireNonNull(runtime, "runtime 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
        this.scanInterval = requirePositive(scanInterval);
        this.executor = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("infinity-agent-governance-deadline", 0).factory()
        );
    }

    /**
     * 在控制面启动后执行首次扫描并注册低频周期扫描。
     *
     * @param arguments Spring Boot 启动参数
     */
    @Override
    public void run(ApplicationArguments arguments) {
        Objects.requireNonNull(arguments, "arguments 不能为空");
        if (!started.compareAndSet(false, true)) {
            return;
        }
        scanSafely();
        periodicScan = executor.scheduleWithFixedDelay(
                this::scanSafely,
                scanInterval.toMillis(),
                scanInterval.toMillis(),
                TimeUnit.MILLISECONDS
        );
    }

    /**
     * 隔离单轮扫描异常，避免定时线程永久停止后续截止时间检查。
     */
    private void scanSafely() {
        try {
            scan();
        } catch (RuntimeException failure) {
            LOGGER.error(
                    "infinity.agent.governance.deadline_scan_failed",
                    AgentLogContext.empty(),
                    failure
            );
        }
    }

    /**
     * 中断过期活动任务，并释放已经终结或不存在任务的治理租约。
     */
    private void scan() {
        var expired = governanceStore.listExpiredTaskReservations(
                clock.instant(),
                SCAN_LIMIT
        );
        int interrupted = 0;
        int released = 0;
        for (GovernanceStore.TaskReservation reservation : expired) {
            AgentTask task = stateStore.findTask(reservation.taskId()).orElse(null);
            if (task == null || task.status().isTerminal()) {
                governanceStore.releaseTask(reservation.tenantRef(), reservation.taskId());
                released++;
                continue;
            }
            // 必须使用 Runtime 公开中断入口，不能直接把 Task 改成终态或释放执行资源。
            if (runtime.interruptTask(reservation.taskId())) {
                interrupted++;
            }
        }
        if (!expired.isEmpty()) {
            LOGGER.info(
                    "infinity.agent.governance.deadline_scan_completed",
                    AgentLogContext.empty(),
                    "expiredCount=" + expired.size()
                            + " interruptedCount=" + interrupted
                            + " releasedCount=" + released
            );
        }
    }

    /**
     * 停止周期扫描并释放专用平台线程。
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
     * 校验扫描间隔严格为正数。
     */
    private static Duration requirePositive(Duration value) {
        Objects.requireNonNull(value, "scanInterval 不能为空");
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException("scanInterval 必须大于零");
        }
        return value;
    }
}
