package dev.infinityagent.runtime.store;

import dev.infinityagent.compaction.model.CompactionRecord;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.runtime.cancellation.ToolAbortSummary;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.task.InputStatus;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.task.QueuedInput;
import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.tool.ToolExecutionRecord;
import dev.infinityagent.domain.tool.ToolExecutionStatus;
import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.domain.tenant.TenantRef;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 提供用于单元测试和确定性场景验收的线程安全内存状态存储。
 */
public final class InMemoryAgentStateStore implements AgentStateStore {
    private static final Set<TaskStatus> INTERRUPTIBLE_TASK_STATUSES = Set.of(
            TaskStatus.CREATED,
            TaskStatus.QUEUED,
            TaskStatus.RUNNING,
            TaskStatus.RECOVERING,
            TaskStatus.WAITING_APPROVAL
    );
    private final Map<UUID, AgentThread> threads = new HashMap<>();
    private final Map<UUID, AgentTurn> turns = new HashMap<>();
    private final Map<UUID, AgentTask> tasks = new HashMap<>();
    private final Map<UUID, AgentStep> steps = new HashMap<>();
    private final Map<UUID, WorldStateSnapshot> worldStateSnapshots = new HashMap<>();
    private final Map<UUID, ToolExecutionRecord> toolExecutions = new HashMap<>();
    private final List<AgentItem> items = new ArrayList<>();
    private final List<TranscriptEntry> transcript = new ArrayList<>();
    private final Map<UUID, CompactionRecord> latestCompactions = new HashMap<>();
    private final Set<Long> compactedTranscriptSequences = new java.util.HashSet<>();
    private final List<QueuedInput> queuedInputs = new ArrayList<>();
    private final AtomicLong itemSequence = new AtomicLong();
    private final AtomicLong transcriptSequence = new AtomicLong();
    private final AtomicLong inputSequence = new AtomicLong();
    /**
     * 创建新的持久化 Agent Thread。
     */
    @Override
    public synchronized AgentThread createThread(
            UUID threadId,
            TenantRef tenantRef,
            ModelRef modelRef,
            WorkspaceRef workspaceRef,
            Instant now
    ) {
        AgentThread thread = AgentThread.create(threadId, tenantRef, modelRef, workspaceRef, now);
        if (threads.putIfAbsent(threadId, thread) != null) {
            throw new IllegalArgumentException("Thread already exists: " + threadId);
        }
        return thread;
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public synchronized Optional<AgentThread> findThread(UUID threadId) {
        return Optional.ofNullable(threads.get(threadId));
    }

    /**
     * 按更新时间和 ID 稳定倒序返回租户可见 Thread。
     */
    @Override
    public synchronized List<AgentThread> listThreads(TenantRef tenantRef, int limit) {
        Objects.requireNonNull(tenantRef, "tenantRef 不能为空");
        if (limit < 1 || limit > 200) {
            throw new IllegalArgumentException("limit 必须位于 1 到 200");
        }
        return threads.values().stream()
                .filter(thread -> thread.tenantRef().equals(tenantRef))
                .sorted(Comparator.comparing(AgentThread::updatedAt)
                        .thenComparing(thread -> thread.id().toString())
                        .reversed())
                .limit(limit)
                .toList();
    }
    /**
     * 更新指定对象的持久化状态。
     */
    private void replaceThreadStatus(UUID threadId, ThreadStatus status, Instant now) {
        AgentThread current = require(threads, threadId, "thread");
        threads.put(threadId, new AgentThread(
                current.id(), current.tenantRef(), current.modelRef(), current.workspaceRef(), status,
                current.version() + 1, current.createdAt(), now
        ));
    }
    /**
     * 创建新的领域对象并持久化其初始状态。
     */
    private AgentTurn insertTurn(
            UUID turnId,
            UUID threadId,
            dev.infinityagent.domain.turn.TurnInputKind inputKind,
            String userInput,
            Instant now
    ) {
        require(threads, threadId, "thread");
        long sequence = turns.values().stream()
                .filter(turn -> turn.threadId().equals(threadId))
                .count() + 1L;
        AgentTurn turn = new AgentTurn(
                turnId, threadId, sequence, TurnStatus.CREATED, inputKind, userInput, now, now
        );
        if (turns.putIfAbsent(turnId, turn) != null) {
            throw new IllegalArgumentException("Turn already exists: " + turnId);
        }
        return turn;
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public synchronized Optional<AgentTurn> findTurn(UUID turnId) {
        return Optional.ofNullable(turns.get(turnId));
    }

    /** 返回最近 Turn，并恢复为从旧到新的阅读顺序。 */
    @Override
    public synchronized List<AgentTurn> listTurns(UUID threadId, int limit) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        if (limit < 1 || limit > 500) {
            throw new IllegalArgumentException("limit 必须位于 1 到 500");
        }
        List<AgentTurn> recent = turns.values().stream()
                .filter(turn -> turn.threadId().equals(threadId))
                .sorted(Comparator.comparingLong(AgentTurn::sequence).reversed())
                .limit(limit)
                .toList();
        ArrayList<AgentTurn> ordered = new ArrayList<>(recent);
        ordered.sort(Comparator.comparingLong(AgentTurn::sequence));
        return List.copyOf(ordered);
    }
    /**
     * 更新指定对象的持久化状态。
     */
    private void replaceTurnStatus(UUID turnId, TurnStatus status, Instant now) {
        AgentTurn current = require(turns, turnId, "turn");
        turns.put(turnId, new AgentTurn(
                current.id(), current.threadId(), current.sequence(), status,
                current.inputKind(), current.userInput(), current.createdAt(), now
        ));
    }
    /**
     * 插入新的持久化记录，并返回数据库中的稳定表示。
     */
    private AgentTask insertTaskInternal(AgentTask task) {
        if (tasks.putIfAbsent(task.id(), task) != null) {
            throw new IllegalArgumentException("Task already exists: " + task.id());
        }
        return task;
    }

    /**
     * 在内存存储的单一监视器内创建唯一活动任务及其初始历史。
     */
    @Override
    public synchronized AgentTask createActiveTask(ActiveTaskCreation creation) {
        AgentTask task = creation.task();
        require(threads, task.threadId(), "thread");
        Optional<AgentTask> active = findActiveTaskForThread(task.threadId());
        if (active.isPresent()) {
            // Active Turn 竞争是正常的 START/STEER 裁决，必须使用显式类型返回；
            // 其他非法状态仍保留原异常，防止 Submission Loop 把存储故障误转为 Steer。
            throw new ActiveTaskConflictException(task.threadId(), active.orElseThrow().id());
        }
        AgentTurn turn = insertTurn(
                task.turnId(), task.threadId(), creation.inputKind(),
                creation.userInput(), creation.createdAt()
        );
        turns.put(turn.id(), new AgentTurn(
                turn.id(), turn.threadId(), turn.sequence(), TurnStatus.QUEUED,
                turn.inputKind(), turn.userInput(), turn.createdAt(), creation.createdAt()
        ));
        insertTaskInternal(task);
        appendItemInternal(task, null, creation.userMessageItem());
        appendItemInternal(task, null, creation.taskQueuedItem());
        return task;
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public synchronized Optional<AgentTask> findTask(UUID taskId) {
        return Optional.ofNullable(tasks.get(taskId));
    }

    /**
     * 按创建时间和 Task ID 的稳定倒序返回 Thread 最近任务。
     *
     * <p>测试存储与 MySQL 实现保持相同语义，确保启动恢复测试不会因为 Map 迭代顺序而偶发漂移。</p>
     */
    @Override
    public synchronized Optional<AgentTask> findLatestTaskForThread(UUID threadId) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        return tasks.values().stream()
                .filter(task -> task.threadId().equals(threadId))
                .max(Comparator.comparing(AgentTask::createdAt)
                        .thenComparing(task -> task.id().toString()));
    }

    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public synchronized Optional<AgentTask> findActiveTaskForThread(UUID threadId) {
        List<AgentTask> active = tasks.values().stream()
                .filter(task -> task.threadId().equals(threadId))
                .filter(task -> !task.status().isTerminal())
                .sorted(Comparator.comparing(AgentTask::createdAt).reversed())
                .toList();
        if (active.size() > 1) {
            throw new IllegalStateException(
                    "Thread has multiple non-terminal tasks: " + threadId
            );
        }
        return active.stream().findFirst();
    }
    /**
     * 仅当任务 attempt 与调用者持有的 fencing token 一致时迁移状态。
     */
    @Override
    public synchronized boolean compareAndSetTaskStatus(
            UUID taskId,
            int expectedTaskAttempt,
            Set<TaskStatus> expected,
            TaskStatus status,
            Instant now
    ) {
        AgentTask current = tasks.get(taskId);
        if (current == null || current.attempt() != expectedTaskAttempt) {
            return false;
        }
        if (!expected.contains(current.status())) {
            return false;
        }
        tasks.put(taskId, current.withStatus(status, now));
        return true;
    }

    /**
     * 在同一个内存监视器内迁移中断状态并追加唯一取消请求 Item。
     */
    @Override
    public synchronized TaskInterruptionOutcome requestTaskInterruption(
            TaskInterruptionRequest request
    ) {
        AgentTask task = tasks.get(request.taskId());
        if (task == null || task.attempt() != request.expectedTaskAttempt()) {
            return TaskInterruptionOutcome.LOST_RACE;
        }
        if (task.status() == TaskStatus.INTERRUPTING) {
            // 首次原子调用已经同时写入审计 Item；重复请求只确认既有中断事实。
            return TaskInterruptionOutcome.ALREADY_REQUESTED;
        }
        if (!INTERRUPTIBLE_TASK_STATUSES.contains(task.status())) {
            return TaskInterruptionOutcome.LOST_RACE;
        }

        // 状态和 Item 在 synchronized 边界内一起对外可见，测试存储不会掩盖
        // MySQL 事务需要保证的“中断状态存在但审计事实缺失”问题。
        AgentTask interrupting = task.withStatus(TaskStatus.INTERRUPTING, request.requestedAt());
        tasks.put(task.id(), interrupting);
        appendItemInternal(interrupting, null, request.cancellationRequestedItem());
        return TaskInterruptionOutcome.REQUESTED;
    }

    /**
     * 原子启动 Task 聚合并追加启动事件。
     */
    @Override
    public synchronized boolean startTaskAttempt(
            UUID taskId,
            int expectedTaskAttempt,
            Set<TaskStatus> expectedStatuses,
            ItemWrite taskStartedItem,
            ItemWrite turnStartedItem,
            Instant now
    ) {
        AgentTask task = tasks.get(taskId);
        if (task == null || task.attempt() != expectedTaskAttempt
                || !expectedStatuses.contains(task.status())) {
            return false;
        }
        tasks.put(taskId, task.withStatus(TaskStatus.RUNNING, now));
        replaceTurnStatus(task.turnId(), TurnStatus.RUNNING, now);
        replaceThreadStatus(task.threadId(), ThreadStatus.RUNNING, now);
        appendItemInternal(task, null, taskStartedItem);
        appendItemInternal(task, null, turnStartedItem);
        return true;
    }
    /**
     * 原子完成步骤、推进任务进度并追加完成 Item。
     */
    @Override
    public synchronized boolean completeStep(
            AgentStep completedStep,
            int expectedTaskAttempt,
            ItemWrite completedItem,
            Instant now
    ) {
        AgentTask task = tasks.get(completedStep.taskId());
        AgentStep current = steps.get(completedStep.id());
        if (task == null || current == null
                || task.attempt() != expectedTaskAttempt
                || current.taskAttempt() != completedStep.taskAttempt()
                || task.status().isTerminal()) {
            return false;
        }
        steps.put(completedStep.id(), completedStep);
        tasks.put(task.id(), task.completeStep(completedStep.sequence(), now));
        appendItemInternal(task, completedStep.id(), completedItem);
        return true;
    }

    /**
     * 在同一内存一致性边界内提交全部工具结果并完成 Step。
     */
    @Override
    public synchronized boolean commitToolObservationBatch(ToolObservationBatch batch) {
        AgentStep completedStep = batch.completedStep();
        AgentTask task = tasks.get(completedStep.taskId());
        AgentStep current = steps.get(completedStep.id());
        if (task == null || current == null
                || task.attempt() != batch.expectedTaskAttempt()
                || current.taskAttempt() != completedStep.taskAttempt()
                || task.status().isTerminal()) {
            return false;
        }

        validateToolObservationBatch(batch, task, current);
        List<TranscriptEntry> existing = transcript.stream()
                .filter(entry -> completedStep.id().equals(entry.stepId()))
                .filter(entry -> entry.type() == TranscriptEntryType.TOOL_RESULT)
                .toList();
        if (current.status() == StepStatus.COMPLETED) {
            // 恢复或网络重试可能重放同一聚合命令。只有全部 Call 都已存在时才把它视为
            // 幂等成功；不完整的已完成 Step 表示旧数据损坏，不能静默补写历史。
            return batch.observations().stream().allMatch(write -> existing.stream().anyMatch(
                    entry -> Objects.equals(entry.callId(), write.callId())
                            && Objects.equals(entry.content(), write.content())
                            && Objects.equals(entry.success(), write.success())
            ));
        }
        if (!existing.isEmpty()) {
            // 新提交边界不接纳旧版逐条写入留下的半批次。恢复器必须显式识别并处理，
            // 否则无法证明 Observation 的原始顺序和唯一性。
            throw new IllegalStateException("Step contains a partial tool observation batch");
        }

        for (TranscriptWrite observation : batch.observations()) {
            appendTranscriptInternal(task, completedStep.id(), observation);
        }
        steps.put(completedStep.id(), completedStep);
        tasks.put(task.id(), task.completeStep(completedStep.sequence(), batch.committedAt()));
        appendItemInternal(task, completedStep.id(), batch.completedItem());
        return true;
    }

    /**
     * 在内存一致性锁内完成 FINAL_READY Step，并原子裁决成功终态或继续 Steer。
     */
    @Override
    public synchronized TaskFinalizationOutcome finalizeFinalResponse(
            FinalResponseFinalization finalization
    ) {
        AgentTask task = tasks.get(finalization.taskId());
        AgentStep step = steps.get(finalization.finalStepId());
        if (task == null || step == null
                || task.attempt() != finalization.expectedTaskAttempt()
                || task.status() != TaskStatus.RUNNING
                || !step.taskId().equals(task.id())
                || step.taskAttempt() != finalization.expectedTaskAttempt()
                || step.status() != StepStatus.FINAL_READY) {
            return TaskFinalizationOutcome.LOST_RACE;
        }

        // 最终响应已经成为持久化事实。无论是否出现晚到 Steer，都先完成 Step 和
        // lastCompletedStep，避免 INPUT_PENDING 分支重复恢复同一个最终采样。
        AgentStep completedStep = step.withStatus(
                StepStatus.COMPLETED,
                finalization.finalizedAt()
        );
        AgentTask progressedTask = task.completeStep(
                completedStep.sequence(),
                finalization.finalizedAt()
        );
        steps.put(step.id(), completedStep);
        tasks.put(task.id(), progressedTask);
        appendItemInternal(task, step.id(), finalization.stepCompletedItem());

        if (hasPendingInput(task.threadId(), task.turnId())) {
            return TaskFinalizationOutcome.INPUT_PENDING;
        }

        tasks.put(task.id(), progressedTask.withStatus(
                TaskStatus.COMPLETED,
                finalization.finalizedAt()
        ));
        replaceTurnStatus(task.turnId(), TurnStatus.COMPLETED, finalization.finalizedAt());
        replaceThreadStatus(task.threadId(), ThreadStatus.IDLE, finalization.finalizedAt());
        appendItemInternal(task, null, finalization.turnCompletedItem());
        return TaskFinalizationOutcome.FINALIZED;
    }
    /** 使用 task attempt fencing 获取租约。 */
    @Override
    public synchronized boolean tryAcquireTaskLease(
            UUID taskId,
            int expectedTaskAttempt,
            String owner,
            Instant now,
            Instant expiresAt
    ) {
        AgentTask task = tasks.get(taskId);
        if (task == null || task.attempt() != expectedTaskAttempt || task.status().isTerminal()) {
            return false;
        }
        boolean currentLeaseAvailable = task.leaseOwner() == null
                || task.leaseExpiresAt() == null
                || !task.leaseExpiresAt().isAfter(now)
                || owner.equals(task.leaseOwner());
        if (!currentLeaseAvailable) {
            return false;
        }
        boolean anotherActive = tasks.values().stream().anyMatch(candidate ->
                !candidate.id().equals(taskId)
                        && candidate.threadId().equals(task.threadId())
                        && !candidate.status().isTerminal()
                        && candidate.leaseOwner() != null
                        && candidate.leaseExpiresAt() != null
                        && candidate.leaseExpiresAt().isAfter(now)
        );
        if (anotherActive) {
            return false;
        }
        tasks.put(taskId, task.withLease(owner, expiresAt, now));
        return true;
    }

    /** 使用 task attempt fencing 续期租约。 */
    @Override
    public synchronized boolean renewTaskLease(
            UUID taskId,
            int expectedTaskAttempt,
            String owner,
            Instant now,
            Instant expiresAt
    ) {
        AgentTask task = tasks.get(taskId);
        if (task == null || task.attempt() != expectedTaskAttempt
                || task.status().isTerminal() || !owner.equals(task.leaseOwner())) {
            return false;
        }
        tasks.put(taskId, task.withLease(owner, expiresAt, now));
        return true;
    }

    /** 使用 task attempt fencing 释放租约。 */
    @Override
    public synchronized void releaseTaskLease(
            UUID taskId,
            int expectedTaskAttempt,
            String owner,
            Instant now
    ) {
        AgentTask task = tasks.get(taskId);
        if (task != null && task.attempt() == expectedTaskAttempt
                && owner.equals(task.leaseOwner())) {
            tasks.put(taskId, task.withoutLease(now));
        }
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public synchronized List<AgentTask> findRecoverableTasks(Instant now) {
        return tasks.values().stream()
                .filter(task -> task.status().mayNeedRestartRecovery())
                .filter(task -> task.leaseExpiresAt() == null || !task.leaseExpiresAt().isAfter(now))
                .sorted(Comparator.comparing(AgentTask::createdAt))
                .toList();
    }
    /**
     * 在内存锁内原子接管 Task、未完成 Step、Tool Ledger、Turn、Thread 与恢复事件。
     *
     * <p>该实现刻意保持与 MySQL {@code beginTaskRecovery} 相同的可观察边界，避免单元测试
     * 通过逐对象写入掩盖生产事务中的半完成恢复状态。</p>
     */
    @Override
    public synchronized Optional<AgentTask> beginTaskRecovery(
            UUID taskId,
            int expectedAttempt,
            String leaseOwner,
            Instant now,
            Instant leaseExpiresAt,
            ItemWrite recoveryStartedItem
    ) {
        Objects.requireNonNull(recoveryStartedItem, "recoveryStartedItem must not be null");
        if (recoveryStartedItem.type() != AgentItemType.RECOVERY_STARTED) {
            throw new IllegalArgumentException(
                    "Recovery claim item must be RECOVERY_STARTED"
            );
        }
        AgentTask current = tasks.get(taskId);
        AgentTask active = current == null
                ? null
                : findActiveTaskForThread(current.threadId()).orElse(null);
        if (current == null
                || active == null
                || !active.id().equals(taskId)
                || current.attempt() != expectedAttempt
                || !current.status().mayNeedRestartRecovery()
                || current.status() == dev.infinityagent.domain.task.TaskStatus.INTERRUPTING
                || current.hasLiveLease(now)) {
            return Optional.empty();
        }
        AgentTurn turn = require(turns, current.turnId(), "turn");
        AgentThread thread = require(threads, current.threadId(), "thread");
        AgentTask recovering = current.startRecovery(now)
                .withLease(leaseOwner, leaseExpiresAt, now);

        // 恢复认领必须同时转移未完成 Step 与整批 Tool Ledger 的 fencing token。
        // 旧执行者仍持有 expectedAttempt，因此其任何晚到 Step/Tool CAS 都会被拒绝。
        List<UUID> adoptedStepIds = new ArrayList<>();
        Map<UUID, AgentStep> adoptedSteps = new HashMap<>();
        for (AgentStep step : List.copyOf(steps.values())) {
            if (!step.taskId().equals(taskId)
                    || step.taskAttempt() != expectedAttempt
                    || step.status() == StepStatus.COMPLETED
                    || step.status() == StepStatus.FAILED
                    || step.status() == StepStatus.ABORTED) {
                continue;
            }
            AgentStep adopted = new AgentStep(
                    step.id(), step.taskId(), step.sequence(), recovering.attempt(), step.status(),
                    step.snapshotFingerprint(), step.toolCatalogHash(), step.worldStateHash(),
                    step.workspaceRevision(), step.createdAt(), now
            );
            adoptedSteps.put(adopted.id(), adopted);
            adoptedStepIds.add(adopted.id());
        }
        Map<UUID, ToolExecutionRecord> adoptedExecutions = new HashMap<>();
        for (ToolExecutionRecord execution : List.copyOf(toolExecutions.values())) {
            if (!adoptedStepIds.contains(execution.stepId())
                    || execution.taskAttempt() != expectedAttempt) {
                continue;
            }
            ToolExecutionStatus adoptedStatus = execution.status() == ToolExecutionStatus.RUNNING
                    ? ToolExecutionStatus.UNKNOWN
                    : execution.status();
            ToolExecutionRecord adopted = new ToolExecutionRecord(
                    execution.id(), execution.threadId(), execution.turnId(), execution.taskId(),
                    recovering.attempt(), execution.stepId(), execution.callIndex(), execution.callId(),
                    execution.toolName(), execution.argumentsJson(), execution.argumentsHash(),
                    execution.snapshotFingerprint(), execution.workspaceRevision(), execution.retryMode(),
                    adoptedStatus, execution.attempt(),
                    adoptedStatus == ToolExecutionStatus.UNKNOWN ? null : execution.success(),
                    execution.output(),
                    adoptedStatus == ToolExecutionStatus.UNKNOWN
                            ? "PROCESS_RESTART" : execution.errorCode(),
                    adoptedStatus == ToolExecutionStatus.UNKNOWN
                            ? "Tool was running when its lease expired" : execution.errorMessage(),
                    adoptedStatus == ToolExecutionStatus.UNKNOWN ? "FATAL" : execution.failureKind(),
                    execution.createdAt(), now
            );
            adoptedExecutions.put(adopted.id(), adopted);
        }

        // 所有关联关系和替换对象先完成校验与构造，再一次性提交内存状态。这样测试存储
        // 与 MySQL 事务具有相同的可观察边界，不会暴露只接管 Task 的半完成状态。
        tasks.put(taskId, recovering);
        steps.putAll(adoptedSteps);
        toolExecutions.putAll(adoptedExecutions);
        turns.put(turn.id(), new AgentTurn(
                turn.id(), turn.threadId(), turn.sequence(), TurnStatus.RECOVERING,
                turn.inputKind(), turn.userInput(), turn.createdAt(), now
        ));
        threads.put(thread.id(), new AgentThread(
                thread.id(), thread.tenantRef(), thread.modelRef(), thread.workspaceRef(),
                ThreadStatus.RECOVERING,
                thread.version() + 1, thread.createdAt(), now
        ));
        appendItemInternal(recovering, null, recoveryStartedItem);
        return Optional.of(recovering);
    }
    /** 在已持有存储监视器时插入经过 attempt 校验的 Step。 */
    private AgentStep insertStepInternal(AgentStep step) {
        AgentTask task = require(tasks, step.taskId(), "task");
        if (task.attempt() != step.taskAttempt() || task.status().isTerminal()) {
            throw new IllegalStateException("Stale task attempt cannot insert step: " + step.taskId());
        }
        boolean duplicateSequence = steps.values().stream().anyMatch(existing ->
                existing.taskId().equals(step.taskId())
                        && existing.sequence() == step.sequence()
                        && existing.taskAttempt() == step.taskAttempt()
        );
        if (duplicateSequence) {
            // 与 MySQL 的 uk_agent_step_task_sequence_attempt 保持同一不变量，避免内存测试
            // 掩盖恢复后重复使用 Step sequence 的真实数据库失败。
            throw new IllegalArgumentException(
                    "Step sequence already exists for task attempt: " + step.taskId()
            );
        }
        if (steps.putIfAbsent(step.id(), step) != null) {
            throw new IllegalArgumentException("Step already exists: " + step.id());
        }
        return step;
    }

    /**
     * 在内存存储的单一临界区中提交采样 Step、世界状态与上下文历史。
     */
    @Override
    public synchronized boolean prepareModelStep(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            int expectedTaskAttempt,
            ModelStepPreparation preparation
    ) {
        AgentTask task = tasks.get(taskId);
        AgentStep step = preparation.step();
        if (!matchesAttempt(task, threadId, turnId, null, expectedTaskAttempt)
                || !step.taskId().equals(taskId)
                || step.taskAttempt() != expectedTaskAttempt
                || steps.containsKey(step.id())) {
            return false;
        }
        insertStepInternal(step);
        saveWorldStateSnapshotInternal(
                threadId, turnId, taskId, step.id(), preparation.worldState(),
                preparation.preparedAt()
        );
        for (TranscriptWrite write : preparation.transcripts()) {
            appendTranscriptInternal(task, step.id(), write);
        }
        for (ItemWrite write : preparation.items()) {
            appendItemInternal(task, step.id(), write);
        }
        return true;
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public synchronized Optional<AgentStep> findStep(UUID stepId) {
        return Optional.ofNullable(steps.get(stepId));
    }
    /**
     * 按照稳定顺序返回符合条件的持久化对象列表。
     */
    @Override
    public synchronized List<AgentStep> listSteps(UUID taskId) {
        return steps.values().stream()
                .filter(step -> step.taskId().equals(taskId))
                .sorted(Comparator.comparingInt(AgentStep::sequence)
                        .thenComparingInt(AgentStep::taskAttempt))
                .toList();
    }
    /**
     * 使用当前 task attempt 校验后更新 Step；恢复器可在新 attempt 下关闭旧 Step。
     */
    @Override
    public synchronized boolean saveStep(AgentStep step, int expectedTaskAttempt) {
        AgentStep current = steps.get(step.id());
        AgentTask task = tasks.get(step.taskId());
        if (current == null || task == null || task.attempt() != expectedTaskAttempt
                || current.taskAttempt() != step.taskAttempt()) {
            return false;
        }
        steps.put(step.id(), step);
        return true;
    }

    /**
     * 原子提交完整模型输出并关闭模型采样阶段。
     */
    @Override
    public synchronized boolean persistModelOutputBatch(ModelOutputBatch batch) {
        AgentTask task = tasks.get(batch.taskId());
        AgentStep step = steps.get(batch.stepId());
        if (task == null || step == null
                || task.attempt() != batch.expectedTaskAttempt()
                || step.taskAttempt() != batch.expectedTaskAttempt()
                || step.status() != batch.expectedStepStatus()) {
            return false;
        }
        for (TranscriptWrite write : batch.transcripts()) {
            appendTranscriptInternal(task, step.id(), write);
        }
        for (ItemWrite write : batch.items()) {
            appendItemInternal(task, step.id(), write);
        }
        steps.put(step.id(), new AgentStep(
                step.id(), step.taskId(), step.sequence(), step.taskAttempt(),
                batch.completedBatchStatus(), step.snapshotFingerprint(), step.toolCatalogHash(),
                step.worldStateHash(), step.workspaceRevision(), step.createdAt(), batch.completedAt()
        ));
        return true;
    }

    /**
     * 在内存锁内原子提交非正常模型响应，并关闭完整任务聚合。
     *
     * <p>该实现与 MySQL 事务保持相同可观察边界：调用方只能看到提交前的 RUNNING
     * 聚合或提交后的完整 FAILED 聚合，不会看到已经保存输出但仍可恢复重采样的中间状态。</p>
     */
    @Override
    public synchronized TaskFinalizationOutcome finalizeModelResponseFailure(
            ModelResponseFailureFinalization finalization
    ) {
        AgentTask task = tasks.get(finalization.taskId());
        AgentStep step = steps.get(finalization.stepId());
        if (task == null || step == null
                || task.attempt() != finalization.expectedTaskAttempt()
                || task.status() != TaskStatus.RUNNING
                || !step.taskId().equals(task.id())
                || step.taskAttempt() != finalization.expectedTaskAttempt()
                || step.status() != finalization.expectedStepStatus()) {
            return TaskFinalizationOutcome.LOST_RACE;
        }
        for (TranscriptWrite write : finalization.transcripts()) {
            appendTranscriptInternal(task, step.id(), write);
        }
        for (ItemWrite write : finalization.items()) {
            appendItemInternal(task, step.id(), write);
        }
        steps.put(step.id(), new AgentStep(
                step.id(), step.taskId(), step.sequence(), step.taskAttempt(), StepStatus.FAILED,
                step.snapshotFingerprint(), step.toolCatalogHash(), step.worldStateHash(),
                step.workspaceRevision(), step.createdAt(), finalization.finalizedAt()
        ));
        tasks.put(task.id(), task.withStatus(TaskStatus.FAILED, finalization.finalizedAt()));
        replaceTurnStatus(task.turnId(), TurnStatus.FAILED, finalization.finalizedAt());
        replaceThreadStatus(task.threadId(), ThreadStatus.FAILED, finalization.finalizedAt());
        appendItemInternal(task, step.id(), finalization.failureItem());
        return TaskFinalizationOutcome.FINALIZED;
    }
    /**
     * 将步骤实际使用的世界状态快照保存在内存账本中。
     *
     * @param threadId 会话标识
     * @param turnId 轮次标识
     * @param taskId 任务标识
     * @param stepId 步骤标识
     * @param snapshot 世界状态快照
     * @param now 持久化时间
     */
    private void saveWorldStateSnapshotInternal(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            WorldStateSnapshot snapshot,
            Instant now
    ) {
        AgentStep step = require(steps, stepId, "step");
        if (!step.taskId().equals(taskId)) {
            throw new IllegalArgumentException("步骤不属于指定任务：" + stepId);
        }
        AgentTask task = require(tasks, taskId, "task");
        if (!task.threadId().equals(threadId) || !task.turnId().equals(turnId)) {
            throw new IllegalArgumentException("世界状态快照关联关系不一致：" + stepId);
        }
        if (task.attempt() != step.taskAttempt()) {
            throw new IllegalStateException("Stale task attempt cannot save world state: " + stepId);
        }
        Objects.requireNonNull(snapshot, "snapshot 不能为空");
        Objects.requireNonNull(now, "now 不能为空");
        WorldStateSnapshot existing = worldStateSnapshots.get(stepId);
        if (existing != null) {
            if (!existing.equals(snapshot)) {
                throw new IllegalStateException("World state snapshot is immutable: " + stepId);
            }
            return;
        }
        worldStateSnapshots.put(stepId, snapshot);
    }

    /**
     * 查询步骤绑定的世界状态快照。
     *
     * @param stepId 步骤标识
     * @return 已持久化快照
     */
    @Override
    public synchronized Optional<WorldStateSnapshot> findWorldStateSnapshot(UUID stepId) {
        return Optional.ofNullable(worldStateSnapshots.get(stepId));
    }

    /**
     * 查询任务最近一个已完成步骤的世界状态快照。
     *
     * @param taskId 任务标识
     * @return 最近完成快照
     */
    @Override
    public synchronized Optional<WorldStateSnapshot> findLatestCompletedWorldStateSnapshot(
            UUID taskId
    ) {
        return listSteps(taskId).stream()
                .filter(step -> step.status() == StepStatus.COMPLETED)
                .sorted(Comparator.comparingInt(AgentStep::sequence)
                        .thenComparingInt(AgentStep::taskAttempt)
                        .reversed())
                .map(step -> worldStateSnapshots.get(step.id()))
                .filter(Objects::nonNull)
                .findFirst();
    }

    /**
     * 使用 task attempt 校验后追加 Transcript。
     */
    @Override
    public synchronized Optional<TranscriptEntry> appendTranscript(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            int expectedTaskAttempt,
            TranscriptEntryType type,
            String callId,
            String toolName,
            Boolean success,
            String content,
            Instant now
    ) {
        AgentTask task = tasks.get(taskId);
        if (!matchesAttempt(task, threadId, turnId, stepId, expectedTaskAttempt)) {
            return Optional.empty();
        }
        return Optional.of(appendTranscriptInternal(
                task,
                stepId,
                new TranscriptWrite(
                        publicId, type, callId, toolName, success, content, now
                )
        ));
    }
    /**
     * 按照稳定顺序返回符合条件的持久化对象列表。
     */
    @Override
    public synchronized List<TranscriptEntry> listThreadTranscript(UUID threadId) {
        List<TranscriptEntry> visible = new ArrayList<>();
        CompactionRecord compaction = latestCompactions.get(threadId);
        if (compaction != null) {
            // Replacement History 必须排在未压缩尾部之前。合成条目只服务模型投影，
            // canonical Transcript 仍保留全部旧条目用于审计和精确恢复。
            visible.add(new TranscriptEntry(
                    compaction.compactedThroughSequence(),
                    compaction.compactionId(),
                    compaction.threadId(),
                    compaction.turnId(),
                    compaction.taskId(),
                    null,
                    TranscriptEntryType.CONTEXT,
                    null,
                    null,
                    null,
                    "<context-compaction>\n" + compaction.summary()
                            + "\n</context-compaction>",
                    compaction.installedAt()
            ));
        }
        transcript.stream()
                .filter(entry -> entry.threadId().equals(threadId))
                .filter(entry -> !compactedTranscriptSequences.contains(entry.sequence()))
                .sorted(Comparator.comparingLong(TranscriptEntry::sequence))
                .forEach(visible::add);
        return List.copyOf(visible);
    }

    /**
     * 在单一内存监视器内校验 Task fence 和可见 head 后安装 Replacement History。
     */
    @Override
    public synchronized boolean install(CompactionRecord record) {
        Objects.requireNonNull(record, "record 不能为空");
        AgentTask task = tasks.get(record.taskId());
        if (task == null || task.attempt() != record.taskAttempt()
                || !task.threadId().equals(record.threadId())
                || !task.turnId().equals(record.turnId())
                || task.status().isTerminal()) {
            return false;
        }
        List<TranscriptEntry> current = listThreadTranscript(record.threadId());
        long currentHead = current.isEmpty() ? 0 : current.getLast().sequence();
        if (currentHead != record.visibleHead()) {
            return false;
        }
        CompactionRecord existing = latestCompactions.get(record.threadId());
        if (existing != null && existing.compactionId().equals(record.compactionId())) {
            return existing.equals(record);
        }
        for (TranscriptEntry entry : transcript) {
            if (entry.threadId().equals(record.threadId())
                    && entry.sequence() <= record.compactedThroughSequence()) {
                compactedTranscriptSequences.add(entry.sequence());
            }
        }
        latestCompactions.put(record.threadId(), record);
        return true;
    }

    /** 查询当前 Thread 最新已安装压缩事实。 */
    @Override
    public synchronized Optional<CompactionRecord> findLatest(UUID threadId) {
        return Optional.ofNullable(latestCompactions.get(threadId));
    }
    /**
     * 按照稳定顺序返回符合条件的持久化对象列表。
     */
    @Override
    public synchronized List<TranscriptEntry> listTaskTranscript(UUID taskId) {
        return transcript.stream()
                .filter(entry -> entry.taskId().equals(taskId))
                .sorted(Comparator.comparingLong(TranscriptEntry::sequence))
                .toList();
    }
    /**
     * 插入新的持久化记录，并返回数据库中的稳定表示。
     */
    @Override
    public synchronized ToolExecutionRecord insertToolExecution(ToolExecutionRecord execution) {
        AgentTask task = tasks.get(execution.taskId());
        if (!matchesAttempt(
                task,
                execution.threadId(),
                execution.turnId(),
                execution.stepId(),
                execution.taskAttempt()
        )) {
            throw new IllegalStateException(
                    "Stale task attempt cannot insert tool execution: " + execution.taskId()
            );
        }
        boolean duplicateCall = toolExecutions.values().stream().anyMatch(existing ->
                existing.taskId().equals(execution.taskId())
                        && existing.callId().equals(execution.callId())
        );
        if (duplicateCall || toolExecutions.putIfAbsent(execution.id(), execution) != null) {
            throw new IllegalArgumentException("Tool execution already exists: " + execution.callId());
        }
        return execution;
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public synchronized Optional<ToolExecutionRecord> findToolExecution(
            UUID taskId,
            String callId
    ) {
        return toolExecutions.values().stream()
                .filter(execution -> execution.taskId().equals(taskId)
                        && execution.callId().equals(callId))
                .findFirst();
    }
    /**
     * 按照稳定顺序返回符合条件的持久化对象列表。
     */
    @Override
    public synchronized List<ToolExecutionRecord> listToolExecutions(UUID taskId) {
        return toolExecutions.values().stream()
                .filter(execution -> execution.taskId().equals(taskId))
                .sorted(Comparator.comparingInt(ToolExecutionRecord::callIndex))
                .toList();
    }
    /**
     * 使用比较并交换语义执行原子状态迁移，防止并发终态覆盖。
     */
    @Override
    public synchronized boolean compareAndSetToolExecution(
            UUID taskId,
            String callId,
            Set<ToolExecutionStatus> expected,
            ToolExecutionRecord replacement
    ) {
        ToolExecutionRecord current = findToolExecution(taskId, callId).orElse(null);
        AgentTask task = tasks.get(taskId);
        if (current == null
                || !current.id().equals(replacement.id())
                || !expected.contains(current.status())
                || task == null
                || task.attempt() != replacement.taskAttempt()
                || !task.threadId().equals(replacement.threadId())
                || !task.turnId().equals(replacement.turnId())) {
            return false;
        }
        toolExecutions.put(replacement.id(), replacement);
        return true;
    }
    /**
     * 根据工具是否跨过派发边界关闭未完成工具账本。
     */
    @Override
    public synchronized ToolAbortSummary closeOpenToolExecutionsForAbort(UUID taskId, Instant now) {
        int aborted = 0;
        int unknown = 0;
        for (ToolExecutionRecord execution : listToolExecutions(taskId)) {
            if (execution.status() == ToolExecutionStatus.PLANNED) {
                ToolExecutionRecord changed = copyToolExecution(
                        execution,
                        ToolExecutionStatus.ABORTED,
                        false,
                        "TASK_ABORTED_BEFORE_DISPATCH",
                        "Task was aborted before tool dispatch",
                        "CANCELLED",
                        now
                );
                toolExecutions.put(changed.id(), changed);
                aborted++;
            } else if (execution.status() == ToolExecutionStatus.RUNNING) {
                ToolExecutionRecord changed = copyToolExecution(
                        execution,
                        ToolExecutionStatus.UNKNOWN,
                        null,
                        "TASK_ABORTED_DURING_EXECUTION",
                        "Task was aborted after tool dispatch; side effect is unknown",
                        "FATAL",
                        now
                );
                toolExecutions.put(changed.id(), changed);
                unknown++;
            }
        }
        return new ToolAbortSummary(aborted, unknown);
    }
    /**
     * 仅当目标任务仍属于指定 Thread 且处于活动状态时，原子追加 Steer 输入。
     */
    @Override
    public synchronized Optional<QueuedInput> tryEnqueueInputForActiveTask(
            UUID publicId,
            UUID threadId,
            UUID targetTurnId,
            UUID targetTaskId,
            dev.infinityagent.domain.turn.TurnInputKind inputKind,
            String content,
            boolean triggerTurn,
            Instant now
    ) {
        QueuedInput duplicate = queuedInputs.stream()
                .filter(existing -> existing.publicId().equals(publicId))
                .findFirst()
                .orElse(null);
        if (duplicate != null) {
            if (!duplicate.threadId().equals(threadId)
                    || !duplicate.targetTurnId().equals(targetTurnId)
                    || !duplicate.targetTaskId().equals(targetTaskId)
                    || duplicate.inputKind() != inputKind
                    || !duplicate.content().equals(content)
                    || duplicate.triggerTurn() != triggerTurn) {
                throw new IllegalStateException("输入 publicId 已绑定到其他事实");
            }
            return Optional.of(duplicate);
        }
        AgentTask task = tasks.get(targetTaskId);
        if (task == null
                || !task.threadId().equals(threadId)
                || !task.turnId().equals(targetTurnId)
                || task.status().isTerminal()
                || task.status() == dev.infinityagent.domain.task.TaskStatus.INTERRUPTING) {
            return Optional.empty();
        }
        QueuedInput input = new QueuedInput(
                inputSequence.incrementAndGet(), publicId, threadId, targetTurnId,
                task.id(), task.attempt(), inputKind, content, triggerTurn, InputStatus.PENDING,
                null, null, now
        );
        queuedInputs.add(input);
        return Optional.of(input);
    }
    /**
     * 在内存存储的单一临界区中认领、记录并确认 Steer 输入。
     */
    @Override
    public synchronized List<QueuedInput> applyPendingInputs(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            int expectedTaskAttempt,
            Instant now
    ) {
        AgentTask task = tasks.get(taskId);
        if (!matchesAttempt(task, threadId, turnId, null, expectedTaskAttempt)) {
            return List.of();
        }
        List<QueuedInput> applied = new ArrayList<>();
        for (int index = 0; index < queuedInputs.size(); index++) {
            QueuedInput input = queuedInputs.get(index);
            if (!input.threadId().equals(threadId)
                    || !input.targetTurnId().equals(turnId)
                    || !input.targetTaskId().equals(taskId)
                    || input.status() != InputStatus.PENDING) {
                continue;
            }
            QueuedInput completed = new QueuedInput(
                    input.sequence(), input.publicId(), input.threadId(), input.targetTurnId(),
                    input.targetTaskId(), input.taskAttempt(), input.inputKind(),
                    input.content(), input.triggerTurn(),
                    InputStatus.APPLIED, now, now, input.createdAt()
            );
            appendTranscriptInternal(task, null, new TranscriptWrite(
                    input.publicId(),
                    input.inputKind() == dev.infinityagent.domain.turn.TurnInputKind.USER
                            ? TranscriptEntryType.USER
                            : TranscriptEntryType.INTERNAL_CONTEXT,
                    null, null, null,
                    input.content(), now
            ));
            appendItemInternal(task, null, new ItemWrite(
                    UUID.randomUUID(),
                    input.inputKind() == dev.infinityagent.domain.turn.TurnInputKind.USER
                            ? AgentItemType.STEER_MESSAGE
                            : AgentItemType.INTERNAL_CONTEXT_ADDED,
                    "{\"inputId\":\"" + input.publicId() + "\"}", now
            ));
            queuedInputs.set(index, completed);
            applied.add(completed);
        }
        return List.copyOf(applied);
    }
    /**
     * 判断当前对象是否满足指定条件。
     */
    @Override
    public synchronized boolean hasPendingInput(UUID threadId, UUID turnId) {
        return queuedInputs.stream().anyMatch(input ->
                input.threadId().equals(threadId)
                        && input.targetTurnId().equals(turnId)
                        && input.status() != InputStatus.APPLIED
        );
    }
    /**
     * 使用 task attempt 校验后追加生命周期 Item。
     */
    @Override
    public synchronized Optional<AgentItem> appendItem(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            int expectedTaskAttempt,
            AgentItemType type,
            String payload,
            Instant now
    ) {
        AgentTask task = tasks.get(taskId);
        if (!matchesAttempt(task, threadId, turnId, stepId, expectedTaskAttempt)) {
            return Optional.empty();
        }
        return Optional.of(appendItemInternal(
                task,
                stepId,
                new ItemWrite(publicId, type, payload, now)
        ));
    }

    /**
     * 原子收口 Task 聚合；成功终结前同时检查是否存在晚到 Steer。
     */
    @Override
    public synchronized TaskFinalizationOutcome finalizeTask(TaskFinalization finalization) {
        AgentTask task = tasks.get(finalization.taskId());
        if (task == null || task.attempt() != finalization.expectedTaskAttempt()
                || !finalization.expectedTaskStatuses().contains(task.status())) {
            return TaskFinalizationOutcome.LOST_RACE;
        }
        if (finalization.requireNoPendingInput()
                && hasPendingInput(task.threadId(), task.turnId())) {
            return TaskFinalizationOutcome.INPUT_PENDING;
        }
        if (finalization.terminalTranscript() != null) {
            appendTranscriptInternal(task, null, finalization.terminalTranscript());
        }
        tasks.put(task.id(), task.withStatus(finalization.taskStatus(), finalization.finalizedAt()));
        replaceTurnStatus(task.turnId(), finalization.turnStatus(), finalization.finalizedAt());
        replaceThreadStatus(task.threadId(), finalization.threadStatus(), finalization.finalizedAt());
        appendItemInternal(task, null, finalization.terminalItem());
        return TaskFinalizationOutcome.FINALIZED;
    }
    /**
     * 查询指定 Thread 的追加式生命周期事件。
     */
    @Override
    public synchronized List<AgentItem> listItems(UUID threadId) {
        return items.stream()
                .filter(item -> item.threadId().equals(threadId))
                .sorted(Comparator.comparingLong(AgentItem::sequence))
                .toList();
    }

    /**
     * 按排他游标返回有界客户端安全事件页面。
     */
    @Override
    public synchronized List<AgentItem> listItemsAfter(
            UUID threadId,
            long afterExclusive,
            int limit
    ) {
        if (afterExclusive < 0 || limit < 1) {
            throw new IllegalArgumentException("Invalid item cursor or limit");
        }
        return items.stream()
                .filter(item -> item.threadId().equals(threadId))
                .filter(item -> item.sequence() > afterExclusive)
                .sorted(Comparator.comparingLong(AgentItem::sequence))
                .limit(limit)
                .toList();
    }

    /** 截取最近 Item，并恢复为客户端阅读顺序。 */
    @Override
    public synchronized List<AgentItem> listRecentItems(UUID threadId, int limit) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        if (limit < 1 || limit > 2_000) {
            throw new IllegalArgumentException("limit 必须位于 1 到 2000");
        }
        List<AgentItem> recent = items.stream()
                .filter(item -> item.threadId().equals(threadId))
                .sorted(Comparator.comparingLong(AgentItem::sequence).reversed())
                .limit(limit)
                .toList();
        ArrayList<AgentItem> ordered = new ArrayList<>(recent);
        ordered.sort(Comparator.comparingLong(AgentItem::sequence));
        return List.copyOf(ordered);
    }

    /**
     * 返回 Thread 当前最大 Item sequence。
     */
    @Override
    public synchronized long latestItemSequence(UUID threadId) {
        return items.stream()
                .filter(item -> item.threadId().equals(threadId))
                .mapToLong(AgentItem::sequence)
                .max()
                .orElse(0L);
    }

    /**
     * 校验 Task、Turn、Thread、Step 与期望 attempt 是否属于同一执行代次。
     */
    private boolean matchesAttempt(
            AgentTask task,
            UUID threadId,
            UUID turnId,
            UUID stepId,
            int expectedTaskAttempt
    ) {
        if (task == null || task.attempt() != expectedTaskAttempt
                || !task.threadId().equals(threadId) || !task.turnId().equals(turnId)) {
            return false;
        }
        if (stepId == null) {
            return true;
        }
        AgentStep step = steps.get(stepId);
        return step != null && step.taskId().equals(task.id())
                && step.taskAttempt() == expectedTaskAttempt;
    }

    /** 在已持有存储监视器时追加 Transcript。 */
    private TranscriptEntry appendTranscriptInternal(
            AgentTask task,
            UUID stepId,
            TranscriptWrite write
    ) {
        TranscriptEntry entry = new TranscriptEntry(
                transcriptSequence.incrementAndGet(),
                write.publicId(),
                task.threadId(),
                task.turnId(),
                task.id(),
                stepId,
                write.type(),
                write.callId(),
                write.toolName(),
                write.success(),
                write.providerState(),
                write.content(),
                write.createdAt()
        );
        transcript.add(entry);
        return entry;
    }

    /** 在已持有存储监视器时追加生命周期 Item。 */
    private AgentItem appendItemInternal(AgentTask task, UUID stepId, ItemWrite write) {
        AgentItem item = new AgentItem(
                itemSequence.incrementAndGet(), write.publicId(), task.threadId(), task.turnId(),
                task.id(), stepId, write.type(), write.payload(), write.createdAt()
        );
        items.add(item);
        return item;
    }

    /**
     * 在发生任何内存写入前校验工具观察批次的关联关系和 Call 唯一性。
     *
     * @param batch 待提交批次
     * @param task 当前任务
     * @param current 当前 Step
     */
    private static void validateToolObservationBatch(
            ToolObservationBatch batch,
            AgentTask task,
            AgentStep current
    ) {
        AgentStep completedStep = batch.completedStep();
        if (completedStep.status() != StepStatus.COMPLETED
                || !current.taskId().equals(task.id())
                || current.sequence() != completedStep.sequence()) {
            throw new IllegalArgumentException("Invalid completed Step in tool observation batch");
        }
        Set<String> callIds = new java.util.HashSet<>();
        for (TranscriptWrite observation : batch.observations()) {
            if (observation.type() != TranscriptEntryType.TOOL_RESULT
                    || observation.callId() == null
                    || !callIds.add(observation.callId())) {
                throw new IllegalArgumentException(
                        "Tool observation batch requires unique TOOL_RESULT call IDs"
                );
            }
        }
    }

    /**
     * 从内存映射中读取指定对象；对象不存在时抛出带类型和标识的异常。
     */
    private static <T> T require(Map<UUID, T> values, UUID id, String type) {
        T value = values.get(id);
        if (value == null) {
            throw new IllegalArgumentException("Unknown " + type + ": " + id);
        }
        return value;
    }

    /**
     * 基于原工具账本创建终态字段更新后的不可变副本。
     */
    private static ToolExecutionRecord copyToolExecution(
            ToolExecutionRecord execution,
            ToolExecutionStatus status,
            Boolean success,
            String errorCode,
            String errorMessage,
            String failureKind,
            Instant now
    ) {
        return new ToolExecutionRecord(
                execution.id(),
                execution.threadId(),
                execution.turnId(),
                execution.taskId(),
                execution.taskAttempt(),
                execution.stepId(),
                execution.callIndex(),
                execution.callId(),
                execution.toolName(),
                execution.argumentsJson(),
                execution.argumentsHash(),
                execution.snapshotFingerprint(),
                execution.workspaceRevision(),
                execution.retryMode(),
                status,
                execution.attempt(),
                success,
                null,
                errorCode,
                errorMessage,
                failureKind,
                execution.createdAt(),
                now
        );
    }
}
