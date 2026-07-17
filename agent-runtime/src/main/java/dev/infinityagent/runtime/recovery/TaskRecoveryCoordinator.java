package dev.infinityagent.runtime.recovery;

import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.scheduler.AgentTaskScheduler;
import dev.infinityagent.runtime.scheduler.TaskHandle;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.tool.ToolExecutionRecord;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.tool.definition.ToolIdempotency;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 扫描失效租约并根据工具幂等性决定重放、终止或人工对账。
 */
public final class TaskRecoveryCoordinator {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(TaskRecoveryCoordinator.class);

    private final AgentStateStore stateStore;
    private final AgentTaskScheduler scheduler;
    private final Clock clock;

    /**
     * 创建任务恢复协调器。
     *
     * @param stateStore 持久化状态端口
     * @param scheduler 任务调度器
     * @param clock 统一时钟
     */
    public TaskRecoveryCoordinator(
            AgentStateStore stateStore,
            AgentTaskScheduler scheduler,
            Clock clock
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }
    /**
     * 扫描租约失效的任务，并执行恢复或人工对账决策。
     *
     * @return 成功重新提交到本节点调度器的任务句柄
     */
    public List<TaskHandle> recoverAbandonedTasks() {
        Instant now = clock.instant();
        List<TaskHandle> submitted = new ArrayList<>();
        for (AgentTask candidate : stateStore.findRecoverableTasks(now)) {
            TaskHandle handle = recoverOne(candidate, now);
            if (handle != null) {
                submitted.add(handle);
            }
        }
        return List.copyOf(submitted);
    }

    /**
     * 尝试独占恢复一个候选任务。
     *
     * <p>先处理未完成中断，再通过 attempt 与 Lease CAS 抢占恢复权；抢占成功后把
     * 所有遗留 RUNNING 工具转为 UNKNOWN，并依据幂等性选择自动重放或人工对账。</p>
     */
    private TaskHandle recoverOne(AgentTask candidate, Instant now) {
        if (candidate.status() == TaskStatus.INTERRUPTING) {
            // 重启发生在中断流程中时不能重新运行任务；此时只补齐 ABORTED 终态。
            scheduler.finalizeAbandonedInterruption(
                    candidate.id(),
                    TaskAbortReason.RESTART_DURING_INTERRUPTION
            );
            return null;
        }

        // attempt 与 Lease 必须一起原子更新，避免多个 Runtime 同时恢复同一任务。
        AgentTask recovering = stateStore.beginTaskRecovery(
                candidate.id(),
                candidate.attempt(),
                scheduler.schedulerId(),
                now,
                scheduler.leaseExpiresAt(now)
        ).orElse(null);
        if (recovering == null) {
            return null;
        }
        stateStore.updateTurnStatus(recovering.turnId(), TurnStatus.RECOVERING, now);
        stateStore.updateThreadStatus(recovering.threadId(), ThreadStatus.RECOVERING, now);
        stateStore.appendItem(
                UUID.randomUUID(),
                recovering.threadId(),
                recovering.turnId(),
                recovering.id(),
                null,
                AgentItemType.RECOVERY_STARTED,
                EventPayloads.recovery("CLAIMED", "EXPIRED_OR_MISSING_LEASE"),
                now
        );

        // 进程已经丢失，原 RUNNING 工具是否产生副作用无法从线程状态判断。
        // 统一转为 UNKNOWN 后再按工具幂等性做恢复决策。
        List<ToolExecutionRecord> unknown = stateStore.markRunningToolExecutionsUnknown(
                recovering.id(),
                now
        );
        boolean unsafe = unknown.stream().anyMatch(execution ->
                ToolIdempotency.NON_IDEMPOTENT.name().equals(execution.retryMode())
        );
        if (unsafe) {
            // 任意一个非幂等 UNKNOWN 调用都会阻断整个任务恢复，避免重复写外部系统。
            stateStore.compareAndSetTaskStatus(
                    recovering.id(),
                    Set.of(TaskStatus.RECOVERING),
                    TaskStatus.RECONCILIATION_REQUIRED,
                    now
            );
            stateStore.updateTurnStatus(
                    recovering.turnId(),
                    TurnStatus.RECONCILIATION_REQUIRED,
                    now
            );
            stateStore.updateThreadStatus(recovering.threadId(), ThreadStatus.FAILED, now);
            stateStore.appendItem(
                    UUID.randomUUID(),
                    recovering.threadId(),
                    recovering.turnId(),
                    recovering.id(),
                    null,
                    AgentItemType.RECOVERY_BLOCKED,
                    EventPayloads.recovery(
                            "BLOCKED",
                            "UNKNOWN_NON_IDEMPOTENT_TOOL_COUNT=" + unknown.size()
                    ),
                    now
            );
            stateStore.releaseTaskLease(
                    recovering.id(),
                    scheduler.schedulerId(),
                    now
            );
            LOGGER.warn(
                    "infinity.agent.recovery.blocked",
                    recovering.threadId(),
                    recovering.turnId(),
                    recovering.id(),
                    "unknownToolExecutions=" + unknown.size()
            );
            return null;
        }

        // 剩余 UNKNOWN 调用均可安全重放，任务重新进入队列；具体调用仍会由
        // ToolCallRuntime 逐条验证 callId、参数哈希和步骤快照。
        stateStore.compareAndSetTaskStatus(
                recovering.id(),
                Set.of(TaskStatus.RECOVERING),
                TaskStatus.QUEUED,
                now
        );
        LOGGER.info(
                "infinity.agent.recovery.queued",
                recovering.threadId(),
                recovering.turnId(),
                recovering.id(),
                "attempt=" + recovering.attempt() + " unknownToolExecutions=" + unknown.size()
        );
        try {
            return scheduler.submit(recovering.id());
        } catch (RuntimeException admissionFailure) {
            // 恢复任务由系统拥有。本地容量暂时不足时不能取消持久化任务，
            // 应释放恢复租约，让后续扫描或其他 Runtime 实例重新准入。
            stateStore.releaseTaskLease(
                    recovering.id(),
                    scheduler.schedulerId(),
                    clock.instant()
            );
            stateStore.appendItem(
                    UUID.randomUUID(),
                    recovering.threadId(),
                    recovering.turnId(),
                    recovering.id(),
                    null,
                    AgentItemType.RECOVERY_DEFERRED,
                    EventPayloads.recovery("DEFERRED", "LOCAL_ADMISSION_UNAVAILABLE"),
                    clock.instant()
            );
            LOGGER.warn(
                    "infinity.agent.recovery.deferred",
                    recovering.threadId(),
                    recovering.turnId(),
                    recovering.id(),
                    "reason=" + admissionFailure.getClass().getSimpleName()
            );
            return null;
        }
    }
}
