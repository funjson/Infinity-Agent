package dev.infinityagent.runtime.recovery;

import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.scheduler.AgentTaskScheduler;
import dev.infinityagent.runtime.scheduler.TaskHandle;
import dev.infinityagent.runtime.exception.ModelConfigurationDriftException;
import dev.infinityagent.runtime.model.TurnModelSnapshotResolver;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.store.ItemWrite;
import dev.infinityagent.runtime.store.TaskFinalization;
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
    private final TurnModelSnapshotResolver modelSnapshotResolver;
    private final Clock clock;

    /**
     * 创建任务恢复协调器。
     *
     * @param stateStore 持久化状态端口
     * @param scheduler 任务调度器
     * @param modelSnapshotResolver 持久化模型快照兼容性解析器
     * @param clock 统一时钟
     */
    public TaskRecoveryCoordinator(
            AgentStateStore stateStore,
            AgentTaskScheduler scheduler,
            TurnModelSnapshotResolver modelSnapshotResolver,
            Clock clock
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
        this.modelSnapshotResolver = Objects.requireNonNull(
                modelSnapshotResolver,
                "modelSnapshotResolver must not be null"
        );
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

        try {
            // Codex 的 TurnContext 固定模型与 Provider。Infinity 在跨进程恢复前先验证
            // 当前节点能否重建同一无凭证执行契约；不兼容节点不得抢占 Lease，避免把
            // 本可由其他节点恢复的任务错误终结为失败。
            modelSnapshotResolver.resolve(candidate);
        } catch (ModelConfigurationDriftException drift) {
            LOGGER.warn(
                    "infinity.agent.recovery.model_incompatible",
                    candidate.threadId(),
                    candidate.turnId(),
                    candidate.id(),
                    "attempt=" + candidate.attempt() + " reason=" + drift.driftKind()
            );
            return null;
        }

        // attempt 与 Lease 必须一起原子更新，避免多个 Runtime 同时恢复同一任务。
        AgentTask recovering = stateStore.beginTaskRecovery(
                candidate.id(),
                candidate.attempt(),
                scheduler.schedulerId(),
                now,
                scheduler.leaseExpiresAt(now),
                new ItemWrite(
                        UUID.randomUUID(),
                        AgentItemType.RECOVERY_STARTED,
                        EventPayloads.recovery("CLAIMED", "EXPIRED_OR_MISSING_LEASE"),
                        now
                )
        ).orElse(null);
        if (recovering == null) {
            return null;
        }

        // beginTaskRecovery 已在同一原子边界中接管 Task/Step/Tool/Turn/Thread 与恢复事件，
        // 并把 RUNNING 工具转为 UNKNOWN。这里仅读取已提交事实做恢复决策，不能再补写聚合状态。
        List<ToolExecutionRecord> unknown = stateStore.listToolExecutions(recovering.id()).stream()
                .filter(execution -> execution.taskAttempt() == recovering.attempt())
                .filter(execution -> execution.status()
                        == dev.infinityagent.domain.tool.ToolExecutionStatus.UNKNOWN)
                .toList();
        boolean unsafe = unknown.stream().anyMatch(execution ->
                ToolIdempotency.NON_IDEMPOTENT.name().equals(execution.retryMode())
        );
        if (unsafe) {
            // 任意一个非幂等 UNKNOWN 调用都会阻断整个任务恢复，避免重复写外部系统。
            stateStore.finalizeTask(new TaskFinalization(
                    recovering.id(), recovering.attempt(), Set.of(TaskStatus.RECOVERING),
                    TaskStatus.RECONCILIATION_REQUIRED,
                    TurnStatus.RECONCILIATION_REQUIRED,
                    ThreadStatus.FAILED,
                    null,
                    new ItemWrite(
                            UUID.randomUUID(), AgentItemType.RECOVERY_BLOCKED,
                            EventPayloads.recovery(
                                    "BLOCKED",
                                    "UNKNOWN_NON_IDEMPOTENT_TOOL_COUNT=" + unknown.size()
                            ),
                            now
                    ),
                    false,
                    now
            ));
            stateStore.releaseTaskLease(
                    recovering.id(),
                    recovering.attempt(),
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
        boolean queued = stateStore.compareAndSetTaskStatus(
                recovering.id(),
                recovering.attempt(),
                Set.of(TaskStatus.RECOVERING),
                TaskStatus.QUEUED,
                now
        );
        if (!queued) {
            // 恢复认领后仍可能与远端中断或管理员终结发生竞争。只有成功把当前
            // attempt 从 RECOVERING 推进到 QUEUED，才允许进入调度器；否则旧恢复者
            // 继续提交会重新打开已经关闭的任务生命周期。
            stateStore.releaseTaskLease(
                    recovering.id(),
                    recovering.attempt(),
                    scheduler.schedulerId(),
                    now
            );
            AgentTask latest = stateStore.findTask(recovering.id()).orElse(recovering);
            if (latest.status() == TaskStatus.INTERRUPTING) {
                scheduler.finalizeAbandonedInterruption(
                        latest.id(),
                        TaskAbortReason.RESTART_DURING_INTERRUPTION
                );
            }
            LOGGER.warn(
                    "infinity.agent.recovery.superseded",
                    recovering.threadId(),
                    recovering.turnId(),
                    recovering.id(),
                    "attempt=" + recovering.attempt() + " observedStatus=" + latest.status()
            );
            return null;
        }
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
                    recovering.attempt(),
                    scheduler.schedulerId(),
                    clock.instant()
            );
            stateStore.appendItem(
                    UUID.randomUUID(),
                    recovering.threadId(),
                    recovering.turnId(),
                    recovering.id(),
                    null,
                    recovering.attempt(),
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
