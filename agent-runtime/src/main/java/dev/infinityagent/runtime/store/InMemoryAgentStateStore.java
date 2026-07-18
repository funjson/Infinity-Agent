package dev.infinityagent.runtime.store;

import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.runtime.cancellation.ToolAbortSummary;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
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

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 提供用于单元测试和离线验收的线程安全内存状态存储。
 */
public final class InMemoryAgentStateStore implements AgentStateStore {
    private final Map<UUID, AgentThread> threads = new HashMap<>();
    private final Map<UUID, AgentTurn> turns = new HashMap<>();
    private final Map<UUID, AgentTask> tasks = new HashMap<>();
    private final Map<UUID, AgentStep> steps = new HashMap<>();
    private final Map<UUID, WorldStateSnapshot> worldStateSnapshots = new HashMap<>();
    private final Map<UUID, ToolExecutionRecord> toolExecutions = new HashMap<>();
    private final List<AgentItem> items = new ArrayList<>();
    private final List<TranscriptEntry> transcript = new ArrayList<>();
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
            ModelRef modelRef,
            WorkspaceRef workspaceRef,
            Instant now
    ) {
        AgentThread thread = AgentThread.create(threadId, modelRef, workspaceRef, now);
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
     * 更新指定对象的持久化状态。
     */
    @Override
    public synchronized void updateThreadStatus(UUID threadId, ThreadStatus status, Instant now) {
        AgentThread current = require(threads, threadId, "thread");
        threads.put(threadId, new AgentThread(
                current.id(), current.modelRef(), current.workspaceRef(), status,
                current.version() + 1, current.createdAt(), now
        ));
    }
    /**
     * 创建新的领域对象并持久化其初始状态。
     */
    @Override
    public synchronized AgentTurn createTurn(
            UUID turnId,
            UUID threadId,
            String userInput,
            Instant now
    ) {
        require(threads, threadId, "thread");
        long sequence = turns.values().stream()
                .filter(turn -> turn.threadId().equals(threadId))
                .count() + 1L;
        AgentTurn turn = new AgentTurn(
                turnId, threadId, sequence, TurnStatus.CREATED, userInput, now, now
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
    /**
     * 更新指定对象的持久化状态。
     */
    @Override
    public synchronized void updateTurnStatus(UUID turnId, TurnStatus status, Instant now) {
        AgentTurn current = require(turns, turnId, "turn");
        turns.put(turnId, new AgentTurn(
                current.id(), current.threadId(), current.sequence(), status,
                current.userInput(), current.createdAt(), now
        ));
    }
    /**
     * 插入新的持久化记录，并返回数据库中的稳定表示。
     */
    @Override
    public synchronized AgentTask insertTask(AgentTask task) {
        if (tasks.putIfAbsent(task.id(), task) != null) {
            throw new IllegalArgumentException("Task already exists: " + task.id());
        }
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
     * 保存对象当前状态，并保留调用方提供的并发约束。
     */
    @Override
    public synchronized void saveTask(AgentTask task) {
        require(tasks, task.id(), "task");
        tasks.put(task.id(), task);
    }
    /**
     * 使用比较并交换语义执行原子状态迁移，防止并发终态覆盖。
     */
    @Override
    public synchronized boolean compareAndSetTaskStatus(
            UUID taskId,
            Set<dev.infinityagent.domain.task.TaskStatus> expected,
            dev.infinityagent.domain.task.TaskStatus status,
            Instant now
    ) {
        AgentTask current = tasks.get(taskId);
        if (current == null || !expected.contains(current.status())) {
            return false;
        }
        tasks.put(taskId, current.withStatus(status, now));
        return true;
    }
    /**
     * 更新指定对象的持久化状态。
     */
    @Override
    public synchronized void updateTaskProgress(UUID taskId, int lastCompletedStep, Instant now) {
        AgentTask current = require(tasks, taskId, "task");
        if (!current.status().isTerminal()) {
            tasks.put(taskId, current.completeStep(lastCompletedStep, now));
        }
    }
    /**
     * 尝试获得任务的独占执行租约；冲突时不阻塞并返回失败。
     */
    @Override
    public synchronized boolean tryAcquireTaskLease(
            UUID taskId,
            String owner,
            Instant now,
            Instant expiresAt
    ) {
        AgentTask task = require(tasks, taskId, "task");
        if (task.status().isTerminal()) {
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
    /**
     * 续期当前 Runtime 持有的任务租约。
     */
    @Override
    public synchronized boolean renewTaskLease(
            UUID taskId,
            String owner,
            Instant now,
            Instant expiresAt
    ) {
        AgentTask task = tasks.get(taskId);
        if (task == null || task.status().isTerminal() || !owner.equals(task.leaseOwner())) {
            return false;
        }
        tasks.put(taskId, task.withLease(owner, expiresAt, now));
        return true;
    }
    /**
     * 释放当前 Runtime 持有的任务租约或资源。
     */
    @Override
    public synchronized void releaseTaskLease(UUID taskId, String owner, Instant now) {
        AgentTask task = tasks.get(taskId);
        if (task != null && owner.equals(task.leaseOwner())) {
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
     * 在内存锁内核对任务尝试次数和过期租约，并原子抢占恢复执行权。
     */
    @Override
    public synchronized Optional<AgentTask> beginTaskRecovery(
            UUID taskId,
            int expectedAttempt,
            String leaseOwner,
            Instant now,
            Instant leaseExpiresAt
    ) {
        AgentTask current = tasks.get(taskId);
        if (current == null
                || current.attempt() != expectedAttempt
                || !current.status().mayNeedRestartRecovery()
                || current.status() == dev.infinityagent.domain.task.TaskStatus.INTERRUPTING
                || current.hasLiveLease(now)) {
            return Optional.empty();
        }
        AgentTask recovering = current.startRecovery(now)
                .withLease(leaseOwner, leaseExpiresAt, now);
        tasks.put(taskId, recovering);
        return Optional.of(recovering);
    }
    /**
     * 插入新的持久化记录，并返回数据库中的稳定表示。
     */
    @Override
    public synchronized AgentStep insertStep(AgentStep step) {
        if (steps.putIfAbsent(step.id(), step) != null) {
            throw new IllegalArgumentException("Step already exists: " + step.id());
        }
        return step;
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
     * 保存对象当前状态，并保留调用方提供的并发约束。
     */
    @Override
    public synchronized void saveStep(AgentStep step) {
        require(steps, step.id(), "step");
        steps.put(step.id(), step);
    }
    /**
     * 批量标记符合条件的未完成记录，并返回受影响结果。
     */
    @Override
    public synchronized void markIncompleteStepsAborted(UUID taskId, Instant now) {
        for (AgentStep step : listSteps(taskId)) {
            if (step.status() != StepStatus.COMPLETED
                    && step.status() != StepStatus.FAILED
                    && step.status() != StepStatus.ABORTED) {
                steps.put(step.id(), new AgentStep(
                        step.id(), step.taskId(), step.sequence(), step.taskAttempt(),
                        StepStatus.ABORTED, step.snapshotFingerprint(), step.toolCatalogHash(),
                        step.worldStateHash(), step.workspaceRevision(), step.createdAt(), now
                ));
            }
        }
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
    @Override
    public synchronized void saveWorldStateSnapshot(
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
        Objects.requireNonNull(snapshot, "snapshot 不能为空");
        Objects.requireNonNull(now, "now 不能为空");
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
     * 以追加方式写入不可变事件或会话记录。
     */
    @Override
    public synchronized TranscriptEntry appendTranscript(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            TranscriptEntryType type,
            String callId,
            String toolName,
            Boolean success,
            String content,
            Instant now
    ) {
        TranscriptEntry entry = new TranscriptEntry(
                transcriptSequence.incrementAndGet(), publicId, threadId, turnId, taskId, stepId,
                type, callId, toolName, success, content, now
        );
        transcript.add(entry);
        return entry;
    }
    /**
     * 按照稳定顺序返回符合条件的持久化对象列表。
     */
    @Override
    public synchronized List<TranscriptEntry> listThreadTranscript(UUID threadId) {
        return transcript.stream()
                .filter(entry -> entry.threadId().equals(threadId))
                .sorted(Comparator.comparingLong(TranscriptEntry::sequence))
                .toList();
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
     * 保存对象当前状态，并保留调用方提供的并发约束。
     */
    @Override
    public synchronized void saveToolExecution(ToolExecutionRecord execution) {
        require(toolExecutions, execution.id(), "tool execution");
        toolExecutions.put(execution.id(), execution);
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
        if (current == null
                || !current.id().equals(replacement.id())
                || !expected.contains(current.status())) {
            return false;
        }
        toolExecutions.put(replacement.id(), replacement);
        return true;
    }
    /**
     * 批量标记符合条件的未完成记录，并返回受影响结果。
     */
    @Override
    public synchronized List<ToolExecutionRecord> markRunningToolExecutionsUnknown(
            UUID taskId,
            Instant now
    ) {
        List<ToolExecutionRecord> affected = new ArrayList<>();
        for (ToolExecutionRecord execution : listToolExecutions(taskId)) {
            if (execution.status() == ToolExecutionStatus.RUNNING) {
                ToolExecutionRecord unknown = new ToolExecutionRecord(
                        execution.id(), execution.threadId(), execution.turnId(), execution.taskId(),
                        execution.stepId(), execution.callIndex(), execution.callId(),
                        execution.toolName(), execution.argumentsJson(), execution.argumentsHash(),
                        execution.snapshotFingerprint(), execution.workspaceRevision(),
                        execution.retryMode(), ToolExecutionStatus.UNKNOWN, execution.attempt(),
                        null, null, "PROCESS_RESTART", "Tool was running when its lease expired",
                        "FATAL", execution.createdAt(), now
                );
                toolExecutions.put(unknown.id(), unknown);
                affected.add(unknown);
            }
        }
        return List.copyOf(affected);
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
     * 把输入或动作追加到有界队列，供后续安全边界消费。
     */
    @Override
    public synchronized QueuedInput enqueueInput(
            UUID publicId,
            UUID threadId,
            UUID targetTurnId,
            String content,
            boolean triggerTurn,
            Instant now
    ) {
        QueuedInput input = new QueuedInput(
                inputSequence.incrementAndGet(), publicId, threadId, targetTurnId,
                content, triggerTurn, now
        );
        queuedInputs.add(input);
        return input;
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
            String content,
            boolean triggerTurn,
            Instant now
    ) {
        AgentTask task = tasks.get(targetTaskId);
        if (task == null
                || !task.threadId().equals(threadId)
                || !task.turnId().equals(targetTurnId)
                || task.status().isTerminal()
                || task.status() == dev.infinityagent.domain.task.TaskStatus.INTERRUPTING) {
            return Optional.empty();
        }
        return Optional.of(enqueueInput(
                publicId,
                threadId,
                targetTurnId,
                content,
                triggerTurn,
                now
        ));
    }
    /**
     * 按入队顺序提取并标记已经消费的待处理输入。
     */
    @Override
    public synchronized List<QueuedInput> drainInputs(UUID threadId, UUID turnId) {
        List<QueuedInput> drained = new ArrayList<>();
        Iterator<QueuedInput> iterator = queuedInputs.iterator();
        while (iterator.hasNext()) {
            QueuedInput input = iterator.next();
            if (input.threadId().equals(threadId)
                    && (input.targetTurnId() == null || input.targetTurnId().equals(turnId))) {
                drained.add(input);
                iterator.remove();
            }
        }
        drained.sort(Comparator.comparingLong(QueuedInput::sequence));
        return List.copyOf(drained);
    }
    /**
     * 判断当前对象是否满足指定条件。
     */
    @Override
    public synchronized boolean hasPendingInput(UUID threadId, UUID turnId) {
        return queuedInputs.stream().anyMatch(input ->
                input.threadId().equals(threadId)
                        && (input.targetTurnId() == null || input.targetTurnId().equals(turnId))
        );
    }
    /**
     * 以追加方式写入不可变事件或会话记录。
     */
    @Override
    public synchronized AgentItem appendItem(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            AgentItemType type,
            String payload,
            Instant now
    ) {
        AgentItem item = new AgentItem(
                itemSequence.incrementAndGet(), publicId, threadId, turnId, taskId, stepId,
                type, payload, now
        );
        items.add(item);
        return item;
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
