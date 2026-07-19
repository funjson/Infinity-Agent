package dev.infinityagent.runtime.store;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.model.TaskModelSnapshot;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.task.InputStatus;
import dev.infinityagent.domain.task.QueuedInput;
import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.tool.ToolExecutionRecord;
import dev.infinityagent.domain.tool.ToolExecutionStatus;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.transcript.ProviderStateRef;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.event.EventPayloads;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证内存存储与 MySQL 实现共同承诺的 Active Turn、attempt fencing 和不可变快照语义。
 */
class InMemoryAgentStateStoreDurabilityTest {
    private static final Instant NOW = Instant.parse("2026-07-18T00:00:00Z");
    private static final ModelRef MODEL = new ModelRef("fake", "deterministic");
    private static final TaskModelSnapshot MODEL_SNAPSHOT = new TaskModelSnapshot(
            MODEL, "FAKE", "测试基础指令", true, false, false, false,
            "default-v1", "default-route-v1"
    );

    /**
     * 验证活动任务唯一、Steer 应用事实保留，以及存在待处理输入时终结操作不会释放 Active Turn。
     */
    @Test
    void activeTurnAndDurableInboxShareOneConsistencyBoundary() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, MODEL, NOW);
        AgentTask task = task(threadId, UUID.randomUUID());
        store.createActiveTask(creation(task, "first"));

        AgentTask competing = task(threadId, UUID.randomUUID());
        ActiveTaskConflictException conflict = assertThrows(
                ActiveTaskConflictException.class,
                () -> store.createActiveTask(creation(competing, "second"))
        );
        assertEquals(threadId, conflict.threadId());
        assertEquals(task.id(), conflict.activeTaskId());

        QueuedInput pending = store.tryEnqueueInputForActiveTask(
                UUID.randomUUID(), threadId, task.turnId(), task.id(), "steer", true, NOW
        ).orElseThrow();
        assertEquals(InputStatus.PENDING, pending.status());
        assertEquals(TaskFinalizationOutcome.INPUT_PENDING, store.finalizeTask(finalization(task)));

        List<QueuedInput> applied = store.applyPendingInputs(
                threadId, task.turnId(), task.id(), task.attempt(), NOW.plusSeconds(1)
        );
        assertEquals(1, applied.size());
        assertEquals(InputStatus.APPLIED, applied.getFirst().status());
        assertTrue(store.applyPendingInputs(
                threadId, task.turnId(), task.id(), task.attempt(), NOW.plusSeconds(2)
        ).isEmpty());
        assertEquals(TaskFinalizationOutcome.FINALIZED, store.finalizeTask(finalization(task)));
    }

    /**
     * 验证晚到 Steer 不会阻止 FINAL_READY Step 完成，但会让活动 Turn 继续采样。
     */
    @Test
    void finalResponseAtomicallyCompletesStepBeforeContinuingPendingInput() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, MODEL, NOW);
        AgentTask task = task(threadId, UUID.randomUUID());
        store.createActiveTask(creation(task, "first"));
        startTask(store, task);
        AgentStep finalStep = prepareFinalReadyStep(store, task, 1);

        store.tryEnqueueInputForActiveTask(
                UUID.randomUUID(), threadId, task.turnId(), task.id(), "steer", true,
                NOW.plusSeconds(1)
        ).orElseThrow();

        assertEquals(
                TaskFinalizationOutcome.INPUT_PENDING,
                store.finalizeFinalResponse(finalResponseFinalization(task, finalStep, 1))
        );
        assertEquals(
                StepStatus.COMPLETED,
                store.findStep(finalStep.id()).orElseThrow().status()
        );
        AgentTask progressed = store.findTask(task.id()).orElseThrow();
        assertEquals(TaskStatus.RUNNING, progressed.status());
        assertEquals(1, progressed.lastCompletedStep());
        assertEquals(TurnStatus.RUNNING, store.findTurn(task.turnId()).orElseThrow().status());
        assertEquals(ThreadStatus.RUNNING, store.findThread(threadId).orElseThrow().status());
        assertEquals(
                List.of(AgentItemType.STEP_COMPLETED),
                store.listItems(threadId).stream()
                        .filter(item -> item.type() == AgentItemType.STEP_COMPLETED)
                        .map(item -> item.type())
                        .toList()
        );
    }

    /**
     * 验证恢复接管后的旧 attempt 不能收口 FINAL_READY Step 或推进聚合状态。
     */
    @Test
    void staleAttemptCannotFinalizeFinalResponse() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, MODEL, NOW);
        AgentTask task = task(threadId, UUID.randomUUID());
        store.createActiveTask(creation(task, "first"));
        startTask(store, task);
        AgentStep finalStep = prepareFinalReadyStep(store, task, 1);

        AgentTask recovering = store.beginTaskRecovery(
                task.id(), 1, "recovery-owner", NOW.plusSeconds(1), NOW.plusSeconds(30),
                recoveryStarted(NOW.plusSeconds(1))
        ).orElseThrow();

        assertEquals(
                TaskFinalizationOutcome.LOST_RACE,
                store.finalizeFinalResponse(finalResponseFinalization(task, finalStep, 1))
        );
        assertEquals(2, recovering.attempt());
        assertEquals(
                StepStatus.FINAL_READY,
                store.findStep(finalStep.id()).orElseThrow().status()
        );
        assertEquals(0, store.findTask(task.id()).orElseThrow().lastCompletedStep());
    }

    /**
     * 验证并发与重复中断请求只迁移一次状态，并只保留一条取消审计事实。
     */
    @Test
    void concurrentAndRepeatedInterruptionKeepsOneAuditFact() throws Exception {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, MODEL, NOW);
        AgentTask task = task(threadId, UUID.randomUUID());
        store.createActiveTask(creation(task, "interrupt"));
        startTask(store, task);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService contenders = Executors.newFixedThreadPool(2)) {
            Future<TaskInterruptionOutcome> first = contenders.submit(() -> {
                ready.countDown();
                assertTrue(start.await(2, TimeUnit.SECONDS));
                return store.requestTaskInterruption(interruptionRequest(
                        task, "IN_MEMORY_FIRST", NOW.plusSeconds(1)
                ));
            });
            Future<TaskInterruptionOutcome> second = contenders.submit(() -> {
                ready.countDown();
                assertTrue(start.await(2, TimeUnit.SECONDS));
                return store.requestTaskInterruption(interruptionRequest(
                        task, "IN_MEMORY_SECOND", NOW.plusSeconds(1)
                ));
            });
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            start.countDown();

            assertEquals(
                    Set.of(
                            TaskInterruptionOutcome.REQUESTED,
                            TaskInterruptionOutcome.ALREADY_REQUESTED
                    ),
                    Set.of(first.get(3, TimeUnit.SECONDS), second.get(3, TimeUnit.SECONDS))
            );
        } finally {
            start.countDown();
        }

        assertEquals(
                TaskInterruptionOutcome.ALREADY_REQUESTED,
                store.requestTaskInterruption(interruptionRequest(
                        task, "IN_MEMORY_REPEAT", NOW.plusSeconds(2)
                ))
        );
        assertEquals(TaskStatus.INTERRUPTING, store.findTask(task.id()).orElseThrow().status());
        assertEquals(1, store.listItems(threadId).stream()
                .filter(item -> item.type() == AgentItemType.TASK_CANCELLATION_REQUESTED)
                .count());
    }

    /**
     * 验证恢复接管后的旧 task attempt 不能写入中断状态或取消审计事实。
     */
    @Test
    void staleAttemptCannotRequestInterruption() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, MODEL, NOW);
        AgentTask task = task(threadId, UUID.randomUUID());
        store.createActiveTask(creation(task, "stale interruption"));
        startTask(store, task);
        store.beginTaskRecovery(
                task.id(), 1, "recovery-owner", NOW.plusSeconds(1), NOW.plusSeconds(30),
                recoveryStarted(NOW.plusSeconds(1))
        ).orElseThrow();

        assertEquals(
                TaskInterruptionOutcome.LOST_RACE,
                store.requestTaskInterruption(interruptionRequest(
                        task, "STALE_ATTEMPT", NOW.plusSeconds(2)
                ))
        );
        assertEquals(0, store.listItems(threadId).stream()
                .filter(item -> item.type() == AgentItemType.TASK_CANCELLATION_REQUESTED)
                .count());
    }

    /**
     * 验证恢复后旧 attempt 不能继续追加模型历史，防止已失去 Lease 的执行器污染新执行。
     */
    @Test
    void staleAttemptCannotAppendTranscript() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, MODEL, NOW);
        AgentTask task = task(threadId, UUID.randomUUID());
        store.createActiveTask(creation(task, "first"));
        store.beginTaskRecovery(
                task.id(), task.attempt(), "recovery-owner", NOW.plusSeconds(1),
                NOW.plusSeconds(30), recoveryStarted(NOW.plusSeconds(1))
        ).orElseThrow();

        assertTrue(store.appendTranscript(
                UUID.randomUUID(), threadId, task.turnId(), task.id(), null, 1,
                TranscriptEntryType.CONTEXT, null, null, null, "stale", NOW.plusSeconds(2)
        ).isEmpty());
        assertTrue(store.appendTranscript(
                UUID.randomUUID(), threadId, task.turnId(), task.id(), null, 2,
                TranscriptEntryType.CONTEXT, null, null, null, "current", NOW.plusSeconds(2)
        ).isPresent());
    }

    /**
     * 验证 Step 与世界状态首次原子绑定后，同一 task attempt 不能复用采样序号。
     *
     * <p>内存实现必须模拟 MySQL 的 {@code uk_agent_step_task_sequence_attempt} 约束，
     * 否则恢复测试可能通过重复序号覆盖采样语义，而真实数据库会在运行时失败。</p>
     */
    @Test
    void modelStepPreparationRejectsDuplicateSequenceWithinTaskAttempt() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, MODEL, NOW);
        AgentTask task = task(threadId, UUID.randomUUID());
        store.createActiveTask(creation(task, "first"));
        UUID stepId = UUID.randomUUID();
        WorldStateSnapshot original = WorldStateSnapshot.create(
                "revision-1",
                List.of(WorldStateSectionSnapshot.create("git-status", "clean", "clean"))
        );
        AgentStep step = new AgentStep(
                stepId, task.id(), 1, task.attempt(), StepStatus.MODEL_RUNNING,
                "snapshot", "tools", original.hash(), "revision-1", NOW, NOW
        );
        assertTrue(store.prepareModelStep(
                threadId, task.turnId(), task.id(), task.attempt(),
                new ModelStepPreparation(step, original, List.of(), List.of(), NOW)
        ));
        assertEquals(original, store.findWorldStateSnapshot(stepId).orElseThrow());

        WorldStateSnapshot changed = WorldStateSnapshot.create(
                "revision-2",
                List.of(WorldStateSectionSnapshot.create("git-status", "modified", "M file"))
        );
        AgentStep duplicateSequence = new AgentStep(
                UUID.randomUUID(), task.id(), 1, task.attempt(), StepStatus.MODEL_RUNNING,
                "snapshot-2", "tools", changed.hash(), "revision-2", NOW, NOW
        );
        assertThrows(IllegalArgumentException.class, () -> store.prepareModelStep(
                threadId, task.turnId(), task.id(), task.attempt(),
                new ModelStepPreparation(
                        duplicateSequence, changed, List.of(), List.of(), NOW.plusSeconds(2)
                )
        ));
    }

    /**
     * 验证恢复认领会原子迁移未完成 Step 与工具账本，旧 attempt 失败而新 attempt 可重放。
     */
    @Test
    void recoveryAtomicallyTransfersIncompleteStepAndToolOwnership() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, MODEL, NOW);
        AgentTask task = task(threadId, UUID.randomUUID());
        store.createActiveTask(creation(task, "first"));
        startTask(store, task);
        UUID stepId = UUID.randomUUID();
        AgentStep step = new AgentStep(
                stepId, task.id(), 1, 1, StepStatus.TOOLS_RUNNING,
                "snapshot", "tools", "world", "revision-1", NOW, NOW
        );
        WorldStateSnapshot snapshot = WorldStateSnapshot.create(
                "revision-1",
                List.of(WorldStateSectionSnapshot.create("git-status", "clean", "clean"))
        );
        step = new AgentStep(
                step.id(), step.taskId(), step.sequence(), step.taskAttempt(), step.status(),
                step.snapshotFingerprint(), step.toolCatalogHash(), snapshot.hash(),
                step.workspaceRevision(), step.createdAt(), step.updatedAt()
        );
        assertTrue(store.prepareModelStep(
                threadId, task.turnId(), task.id(), task.attempt(),
                new ModelStepPreparation(step, snapshot, List.of(), List.of(), NOW)
        ));
        ToolExecutionRecord running = toolExecution(task, stepId, 1, ToolExecutionStatus.RUNNING, 1);
        store.insertToolExecution(running);

        AgentTask recovering = store.beginTaskRecovery(
                task.id(), 1, "recovery-owner", NOW.plusSeconds(1), NOW.plusSeconds(30),
                recoveryStarted(NOW.plusSeconds(1))
        ).orElseThrow();
        assertEquals(2, recovering.attempt());
        assertEquals(TurnStatus.RECOVERING, store.findTurn(task.turnId()).orElseThrow().status());
        assertEquals(ThreadStatus.RECOVERING, store.findThread(threadId).orElseThrow().status());
        assertEquals(
                AgentItemType.RECOVERY_STARTED,
                store.listItems(threadId).getLast().type()
        );
        assertEquals(2, store.findStep(stepId).orElseThrow().taskAttempt());
        ToolExecutionRecord adopted = store.findToolExecution(task.id(), running.callId())
                .orElseThrow();
        assertEquals(2, adopted.taskAttempt());
        assertEquals(ToolExecutionStatus.UNKNOWN, adopted.status());

        ToolExecutionRecord staleSuccess = toolExecution(
                task, stepId, 1, ToolExecutionStatus.SUCCEEDED, 1
        );
        staleSuccess = copyToolIdentity(running, staleSuccess);
        assertFalse(store.compareAndSetToolExecution(
                task.id(), running.callId(), Set.of(ToolExecutionStatus.UNKNOWN), staleSuccess
        ));

        ToolExecutionRecord retry = toolExecution(
                task, stepId, 2, ToolExecutionStatus.PLANNED, adopted.attempt() + 1
        );
        retry = copyToolIdentity(adopted, retry);
        assertTrue(store.compareAndSetToolExecution(
                task.id(), running.callId(), Set.of(ToolExecutionStatus.UNKNOWN), retry
        ));
    }

    /**
     * 验证模型失败聚合提交后即使 Harness 未再执行任何代码，恢复扫描也不会重新采样。
     */
    @Test
    void terminatedModelResponseHasNoCrashWindowForResampling() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, MODEL, NOW);
        AgentTask task = task(threadId, UUID.randomUUID());
        store.createActiveTask(creation(task, "模型非正常终态"));
        startTask(store, task);
        WorldStateSnapshot snapshot = WorldStateSnapshot.create(
                "revision-1",
                List.of(WorldStateSectionSnapshot.create("git-status", "clean", "clean"))
        );
        AgentStep step = new AgentStep(
                UUID.randomUUID(), task.id(), 1, task.attempt(), StepStatus.MODEL_RUNNING,
                "snapshot", "tools", snapshot.hash(), "revision-1", NOW, NOW
        );
        assertTrue(store.prepareModelStep(
                task.threadId(), task.turnId(), task.id(), task.attempt(),
                new ModelStepPreparation(step, snapshot, List.of(), List.of(), NOW)
        ));

        ModelResponseFailureFinalization finalization = new ModelResponseFailureFinalization(
                task.id(), task.attempt(), step.id(), StepStatus.MODEL_RUNNING,
                List.of(
                        new TranscriptWrite(
                                UUID.randomUUID(), TranscriptEntryType.ASSISTANT_TEXT,
                                null, null, null, "已完成文本", NOW.plusSeconds(1)
                        ),
                        new TranscriptWrite(
                                UUID.randomUUID(), TranscriptEntryType.PROVIDER_STATE,
                                null, null, null,
                                new ProviderStateRef("fake", "FAKE", "completed_state", true),
                                "{\"state\":\"completed\"}",
                                NOW.plusSeconds(1)
                        )
                ),
                List.of(new ItemWrite(
                        UUID.randomUUID(), AgentItemType.MODEL_TEXT, "{}", NOW.plusSeconds(1)
                )),
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.ERROR,
                        "{\"code\":\"MODEL_MAX_OUTPUT_REACHED\"}",
                        NOW.plusSeconds(1)
                ),
                NOW.plusSeconds(1)
        );
        assertEquals(
                TaskFinalizationOutcome.FINALIZED,
                store.finalizeModelResponseFailure(finalization)
        );

        // 此处模拟进程在聚合事务返回后立即退出：没有额外 Harness finalizeTask 调用。
        assertEquals(StepStatus.FAILED, store.findStep(step.id()).orElseThrow().status());
        assertEquals(TaskStatus.FAILED, store.findTask(task.id()).orElseThrow().status());
        assertEquals(TurnStatus.FAILED, store.findTurn(task.turnId()).orElseThrow().status());
        assertEquals(ThreadStatus.FAILED, store.findThread(threadId).orElseThrow().status());
        assertTrue(store.findRecoverableTasks(NOW.plusSeconds(60)).isEmpty());
        assertTrue(store.findActiveTaskForThread(threadId).isEmpty());
        assertEquals(
                List.of(
                        TranscriptEntryType.ASSISTANT_TEXT,
                        TranscriptEntryType.PROVIDER_STATE
                ),
                store.listTaskTranscript(task.id()).stream().map(entry -> entry.type()).toList()
        );
        assertEquals(
                TaskFinalizationOutcome.LOST_RACE,
                store.finalizeModelResponseFailure(finalization)
        );
    }

    /** 创建测试使用的初始普通任务。 */
    private static AgentTask task(UUID threadId, UUID turnId) {
        return AgentTask.regular(
                UUID.randomUUID(), threadId, turnId, MODEL_SNAPSHOT, 8, 4096, true,
                "configuration", NOW
        ).withStatus(TaskStatus.QUEUED, NOW);
    }

    /** 创建原子 Active Turn 分配命令。 */
    private static ActiveTaskCreation creation(AgentTask task, String userInput) {
        return new ActiveTaskCreation(
                task,
                userInput,
                new ItemWrite(UUID.randomUUID(), AgentItemType.USER_MESSAGE, "{}", NOW),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TASK_QUEUED, "{}", NOW),
                NOW
        );
    }

    /** 创建要求收件箱为空的成功终结命令。 */
    private static TaskFinalization finalization(AgentTask task) {
        return new TaskFinalization(
                task.id(), task.attempt(), Set.of(TaskStatus.QUEUED),
                TaskStatus.COMPLETED, TurnStatus.COMPLETED, ThreadStatus.IDLE,
                null,
                new ItemWrite(UUID.randomUUID(), AgentItemType.TURN_COMPLETED, "{}", NOW),
                true,
                NOW.plusSeconds(3)
        );
    }

    /** 创建已经完整持久化最终模型响应的 Step。 */
    private static AgentStep prepareFinalReadyStep(
            InMemoryAgentStateStore store,
            AgentTask task,
            int sequence
    ) {
        WorldStateSnapshot snapshot = WorldStateSnapshot.create(
                "revision-1",
                List.of(WorldStateSectionSnapshot.create("git-status", "clean", "clean"))
        );
        AgentStep step = new AgentStep(
                UUID.randomUUID(), task.id(), sequence, task.attempt(), StepStatus.MODEL_RUNNING,
                "snapshot", "tools", snapshot.hash(), "revision-1", NOW, NOW
        );
        assertTrue(store.prepareModelStep(
                task.threadId(), task.turnId(), task.id(), task.attempt(),
                new ModelStepPreparation(step, snapshot, List.of(), List.of(), NOW)
        ));
        assertTrue(store.persistModelOutputBatch(new ModelOutputBatch(
                task.id(), step.id(), task.attempt(), StepStatus.MODEL_RUNNING,
                StepStatus.FINAL_READY, List.of(), List.of(), NOW.plusSeconds(1)
        )));
        return store.findStep(step.id()).orElseThrow();
    }

    /** 创建 FINAL_READY Step 与成功聚合单事务收口命令。 */
    private static FinalResponseFinalization finalResponseFinalization(
            AgentTask task,
            AgentStep step,
            int expectedAttempt
    ) {
        return new FinalResponseFinalization(
                task.id(), expectedAttempt, step.id(),
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.STEP_COMPLETED, "{}", NOW.plusSeconds(2)
                ),
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.TURN_COMPLETED, "{}", NOW.plusSeconds(2)
                ),
                NOW.plusSeconds(2)
        );
    }

    /** 创建与恢复认领同事务追加的生命周期事件。 */
    private static ItemWrite recoveryStarted(Instant now) {
        return new ItemWrite(UUID.randomUUID(), AgentItemType.RECOVERY_STARTED, "{}", now);
    }

    /** 创建带安全来源和稳定原因的原子中断请求命令。 */
    private static TaskInterruptionRequest interruptionRequest(
            AgentTask task,
            String source,
            Instant now
    ) {
        return new TaskInterruptionRequest(
                task.id(),
                task.attempt(),
                new ItemWrite(
                        UUID.randomUUID(),
                        AgentItemType.TASK_CANCELLATION_REQUESTED,
                        EventPayloads.cancellationRequested(TaskAbortReason.USER_INTERRUPTED, source),
                        now
                )
        );
    }

    /** 使用与生产调度器一致的 attempt fencing 启动任务聚合。 */
    private static void startTask(InMemoryAgentStateStore store, AgentTask task) {
        assertTrue(store.startTaskAttempt(
                task.id(), task.attempt(), Set.of(TaskStatus.QUEUED),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TASK_STARTED, "{}", NOW),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TURN_STARTED, "{}", NOW),
                NOW
        ));
    }

    /** 创建指定 Task attempt 和状态的工具账本。 */
    private static ToolExecutionRecord toolExecution(
            AgentTask task,
            UUID stepId,
            int taskAttempt,
            ToolExecutionStatus status,
            int toolAttempt
    ) {
        return new ToolExecutionRecord(
                UUID.randomUUID(), task.threadId(), task.turnId(), task.id(), taskAttempt,
                stepId, 0, "call-1", "echo", "{}", "arguments", "snapshot",
                "revision-1", "IDEMPOTENT", status, toolAttempt,
                status == ToolExecutionStatus.SUCCEEDED ? Boolean.TRUE : null,
                status == ToolExecutionStatus.SUCCEEDED ? "ok" : null,
                null, null, null, NOW, NOW.plusSeconds(1)
        );
    }

    /** 把状态副本绑定到原账本稳定标识，模拟同一调用的晚到 CAS。 */
    private static ToolExecutionRecord copyToolIdentity(
            ToolExecutionRecord identity,
            ToolExecutionRecord state
    ) {
        return new ToolExecutionRecord(
                identity.id(), identity.threadId(), identity.turnId(), identity.taskId(),
                state.taskAttempt(), identity.stepId(), identity.callIndex(), identity.callId(),
                identity.toolName(), identity.argumentsJson(), identity.argumentsHash(),
                identity.snapshotFingerprint(), identity.workspaceRevision(), identity.retryMode(),
                state.status(), state.attempt(), state.success(), state.output(), state.errorCode(),
                state.errorMessage(), state.failureKind(), identity.createdAt(), state.updatedAt()
        );
    }
}
