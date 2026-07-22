package dev.infinityagent.runtime.submission;

import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.api.RunTurnCommand;
import dev.infinityagent.runtime.api.RunTurnResult;
import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.scheduler.ActiveTaskHandle;
import dev.infinityagent.runtime.scheduler.AgentTaskScheduler;
import dev.infinityagent.runtime.scheduler.TaskHandle;
import dev.infinityagent.runtime.store.ActiveTaskConflictException;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.store.ItemWrite;
import dev.infinityagent.runtime.store.TaskFinalization;
import dev.infinityagent.runtime.store.TaskInterruptionOutcome;
import dev.infinityagent.runtime.store.TaskInterruptionRequest;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.domain.task.QueuedInput;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * 串行化当前 JVM 内同一 Thread 的用户输入、中断和 Steer，并处理跨 JVM Active Turn 裁决。
 */
public final class SessionSubmissionLoop implements AutoCloseable {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(SessionSubmissionLoop.class);

    private final UUID threadId;
    private final AgentStateStore stateStore;
    private final AgentTaskScheduler scheduler;
    private final Function<RunTurnCommand, AgentTask> activeTaskFactory;
    private final Clock clock;
    private final ArrayBlockingQueue<Operation> queue;
    private final ExecutorService dispatcher;
    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * 为一个 Thread 创建有界单线程提交循环并立即启动分发器。
     *
     * @param threadId 会话标识
     * @param stateStore 持久化状态端口
     * @param scheduler 任务调度器
     * @param activeTaskFactory 在 Active Turn 事务中创建新任务的函数
     * @param clock 统一时钟
     * @param capacity Thread 级输入队列容量
     */
    public SessionSubmissionLoop(
            UUID threadId,
            AgentStateStore stateStore,
            AgentTaskScheduler scheduler,
            Function<RunTurnCommand, AgentTask> activeTaskFactory,
            Clock clock,
            int capacity
    ) {
        this.threadId = Objects.requireNonNull(threadId, "threadId must not be null");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
        this.activeTaskFactory = Objects.requireNonNull(
                activeTaskFactory,
                "activeTaskFactory must not be null"
        );
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.queue = new ArrayBlockingQueue<>(capacity, true);
        this.dispatcher = Executors.newSingleThreadExecutor(
                Thread.ofVirtual().name("infinity-agent-session-" + threadId, 0).factory()
        );
        this.dispatcher.submit(this::dispatchLoop);
    }
    /**
     * 提交用户输入，并同步等待提交循环决定 START 或 STEER。
     *
     * @param command 用户输入命令
     * @return 提交回执
     */
    public SubmissionReceipt submit(RunTurnCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        if (!threadId.equals(command.threadId())) {
            throw new IllegalArgumentException("command belongs to another thread");
        }
        CompletableFuture<SubmissionReceipt> submissionDecision = new CompletableFuture<>();
        offer(new SubmitOperation(command, submissionDecision));
        return awaitDecision(submissionDecision);
    }
    /**
     * 将中断操作排入与用户输入相同的有序队列。
     *
     * @param reason 中断原因
     * @return 找到活动任务并写入中断请求时返回 {@code true}
     */
    public boolean interrupt(TaskAbortReason reason) {
        Objects.requireNonNull(reason, "reason must not be null");
        CompletableFuture<Boolean> interruptionDecision = new CompletableFuture<>();
        offer(new InterruptOperation(reason, interruptionDecision));
        return awaitDecision(interruptionDecision);
    }

    /**
     * 将操作写入有界队列，并在关闭或容量耗尽时快速失败。
     *
     * @param operation 待分发操作
     */
    private void offer(Operation operation) {
        if (closed.get()) {
            throw new IllegalStateException("submission loop is closed");
        }
        if (!queue.offer(operation)) {
            throw new RejectedExecutionException(
                    "Thread submission queue is full: " + threadId
            );
        }
    }

    /**
     * 在单一虚拟线程中顺序处理提交、中断和停止操作。
     *
     * <p>单线程只保证当前 JVM 内的操作顺序；跨节点活动任务判断仍通过持久化条件写
     * 和任务 Lease 裁决。</p>
     */
    private void dispatchLoop() {
        while (!closed.get()) {
            try {
                Operation operation = queue.take();
                if (operation instanceof StopOperation) {
                    return;
                }
                if (operation instanceof SubmitOperation submit) {
                    processSubmit(submit);
                } else if (operation instanceof InterruptOperation interrupt) {
                    processInterrupt(interrupt);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException unexpected) {
                LOGGER.error(
                        "infinity.agent.submission_loop.failed",
                        threadId,
                        null,
                        null,
                        unexpected
                );
            }
        }
    }

    /**
     * 解析用户输入应当启动新 Turn 还是作为 Steer 注入活动 Turn。
     *
     * <p>该方法只在当前 Thread 的单线程提交循环中执行，因此活动任务检查、Steer
     * 入队和新任务分配具有稳定顺序；跨 JVM 竞争仍由存储层条件写入裁决。</p>
     */
    private void processSubmit(SubmitOperation operation) {
        try {
            // Future 只在消息处理边界完成一次。下层方法返回普通结果，不能跨层持有
            // 回调对象；这样 START/STEER 分支和异常路径可以按同步流程从上到下阅读。
            operation.submissionDecision().complete(resolveSubmission(operation.command()));
        } catch (RuntimeException failure) {
            operation.submissionDecision().completeExceptionally(failure);
        }
    }

    /**
     * 以同步决策流程解析一次输入应该 START 还是 STEER。
     *
     * <p>该方法虽然运行在分发器虚拟线程中，但内部不创建额外异步链。唯一需要等待的
     * 本地任务完成屏障用于解决“观察到活动任务、条件 Steer 时任务刚好结束”的竞争。</p>
     *
     * @param command 当前用户输入命令
     * @return STARTED 或 STEERED 回执
     */
    private SubmissionReceipt resolveSubmission(RunTurnCommand command) {
        UUID submissionId = UUID.randomUUID();
        // 最多重读一次活动任务：第一次 Steer 失败可能只是目标任务恰好完成。
        // 第二次仍无活动任务后才创建新 Turn，防止竞态造成重复分配。
        for (int resolutionAttempt = 0; resolutionAttempt < 2; resolutionAttempt++) {
            Optional<ActiveTaskHandle> active = activeTaskForThread();
            if (active.isEmpty()) {
                break;
            }
            ActiveTaskHandle target = active.orElseThrow();
            Optional<SubmissionReceipt> steered = trySteer(command, submissionId, target);
            if (steered.isPresent()) {
                return steered.orElseThrow();
            }

            // 当前事务与任务完成发生竞态。对于本地任务，内存完成屏障可以给出确定结果；
            // 对于远端租约拥有者，在分配新 Turn 前需要再次读取持久化状态。
            Optional<CompletableFuture<RunTurnResult>> localTaskCompletion =
                    target.handle().localCompletion();
            if (localTaskCompletion.isPresent()) {
                awaitDecision(localTaskCompletion.orElseThrow());
            }
        }
        return startNewTask(command, submissionId);
    }

    /**
     * 持久化并调度新的 Turn/Task；跨节点 Active Turn 冲突只允许转化为一次 Steer。
     *
     * @param command 当前用户输入命令
     * @param submissionId 稳定提交标识
     * @return 新任务回执或并发冲突转换后的 Steer 回执
     */
    private SubmissionReceipt startNewTask(RunTurnCommand command, UUID submissionId) {
        AgentTask allocatedTask = null;
        try {
            AgentTask task;
            try {
                // 任务和 Turn 必须先原子持久化，再进入有界调度器，确保 Lease、事件和
                // 失败补偿都能关联稳定标识。
                task = activeTaskFactory.apply(command);
            } catch (ActiveTaskConflictException conflict) {
                // 两个 JVM 可能同时看不到 Active Turn。数据库行锁只允许一个 START
                // 胜出；失败方只针对这个显式裁决重读一次，其他存储异常不能伪装成 Steer。
                Optional<SubmissionReceipt> steered = resolveConcurrentStartAsSteer(
                        command,
                        submissionId,
                        conflict
                );
                if (steered.isPresent()) {
                    return steered.orElseThrow();
                }
                throw conflict;
            }
            allocatedTask = task;
            TaskHandle handle = scheduler.submit(task.id());
            return new SubmissionReceipt(
                    submissionId,
                    threadId,
                    task.turnId(),
                    task.id(),
                    SubmissionDisposition.STARTED,
                    handle
            );
        } catch (RuntimeException failure) {
            if (allocatedTask != null) {
                compensateRejectedAllocation(allocatedTask, failure);
            }
            throw failure;
        }
    }

    /**
     * 查询当前 Thread 的活动任务，优先返回包含本地完成屏障的句柄。
     *
     * @return 本地或远端活动任务
     */
    private Optional<ActiveTaskHandle> activeTaskForThread() {
        Optional<ActiveTaskHandle> local = scheduler.activeTaskForThread(threadId);
        if (local.isPresent()) {
            return local;
        }
        return stateStore.findActiveTaskForThread(threadId)
                .map(task -> new ActiveTaskHandle(
                        task.id(),
                        task.turnId(),
                        TaskHandle.detached(task.id())
                ));
    }

    /**
     * 把跨 JVM Active Turn 竞争失败的 fresh input 尝试转换为一次 Steer。
     *
     * <p>该方法只重读一次活动任务，也只调用一次
     * {@link AgentStateStore#tryEnqueueInputForActiveTask}。若胜出任务已经结束或再次发生
     * 状态竞争，则保留原 {@link ActiveTaskConflictException} 失败；不能循环重试并把输入
     * 投递到语义上不同的后续 Turn。</p>
     *
     * @param command 当前用户输入命令
     * @param submissionId 稳定提交标识
     * @param conflict Store 返回的活动槽位竞争裁决
     * @return 成功投递时返回 Steer 回执，目标任务已变化时返回空
     */
    private Optional<SubmissionReceipt> resolveConcurrentStartAsSteer(
            RunTurnCommand command,
            UUID submissionId,
            ActiveTaskConflictException conflict
    ) {
        Optional<ActiveTaskHandle> active = activeTaskForThread();
        if (active.isEmpty()) {
            LOGGER.warn(
                    "infinity.agent.input.start_conflict_unresolved",
                    threadId,
                    null,
                    conflict.activeTaskId(),
                    "submissionId=" + submissionId + " reason=ACTIVE_TASK_NOT_FOUND"
            );
            return Optional.empty();
        }

        ActiveTaskHandle target = active.orElseThrow();
        Optional<SubmissionReceipt> steered = trySteer(command, submissionId, target);
        if (steered.isEmpty()) {
            LOGGER.warn(
                    "infinity.agent.input.start_conflict_unresolved",
                    threadId,
                    target.turnId(),
                    target.taskId(),
                    "submissionId=" + submissionId + " reason=ACTIVE_TASK_CHANGED"
            );
            return Optional.empty();
        }
        LOGGER.info(
                "infinity.agent.input.start_conflict_resolved",
                threadId,
                target.turnId(),
                target.taskId(),
                "submissionId=" + submissionId
                        + " winningTaskId=" + conflict.activeTaskId()
        );
        return steered;
    }

    /**
     * 以条件写入方式把输入投递给仍处于活动状态的目标任务。
     *
     * <p>该方法只返回普通结果，不完成 Submission Future。异步响应边界统一保留在
     * {@link #processSubmit(SubmitOperation)}，避免深层分支提前完成等待方。</p>
     *
     * @param command 当前用户输入命令
     * @param submissionId 稳定提交标识
     * @param target 当前观察到的活动任务
     * @return 条件写入成功时返回回执，失去活动任务竞争时返回空
     */
    private Optional<SubmissionReceipt> trySteer(
            RunTurnCommand command,
            UUID submissionId,
            ActiveTaskHandle target
    ) {
        Optional<QueuedInput> queued = stateStore.tryEnqueueInputForActiveTask(
                submissionId,
                threadId,
                target.turnId(),
                target.taskId(),
                command.userMessage(),
                false,
                clock.instant()
        );
        if (queued.isEmpty()) {
            return Optional.empty();
        }
        LOGGER.info(
                "infinity.agent.input.steered",
                threadId,
                target.turnId(),
                target.taskId(),
                "submissionId=" + submissionId + " localOwner=" + target.handle().isLocal()
        );
        return Optional.of(new SubmissionReceipt(
                submissionId,
                threadId,
                target.turnId(),
                target.taskId(),
                SubmissionDisposition.STEERED,
                target.handle()
        ));
    }

    /**
     * 对已经持久化、但未被调度器接纳的任务执行补偿收口。
     *
     * <p>补偿失败不能替换原始准入异常，否则调用方会看到次要故障，恢复扫描也失去
     * 原任务失败原因。补偿异常作为 suppressed 保留，并记录不含输入正文的安全事件。</p>
     *
     * @param task 已经持久化的新任务
     * @param admissionFailure 原始调度准入异常
     */
    private void compensateRejectedAllocation(
            AgentTask task,
            RuntimeException admissionFailure
    ) {
        try {
            cancelRejectedAllocation(task, admissionFailure);
        } catch (RuntimeException finalizationFailure) {
            admissionFailure.addSuppressed(finalizationFailure);
            LOGGER.error(
                    "infinity.agent.task.admission_finalization_failed",
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    finalizationFailure
            );
        }
    }

    /**
     * 处理任务持久化之后、调度器准入之前发生的失败。
     *
     * <p>任务必须先获得持久化标识，才能参与租约和事件关联；有界调度器拒绝准入时，
     * 必须显式取消本次分配，不能遗留会被恢复扫描误执行的孤儿排队任务。</p>
     */
    private void cancelRejectedAllocation(AgentTask task, RuntimeException failure) {
        var now = clock.instant();
        stateStore.finalizeTask(new TaskFinalization(
                task.id(), task.attempt(),
                java.util.Set.of(TaskStatus.CREATED, TaskStatus.QUEUED),
                TaskStatus.CANCELLED, TurnStatus.CANCELLED, ThreadStatus.IDLE,
                null,
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.TASK_REJECTED,
                        EventPayloads.error(
                                "TASK_ADMISSION_REJECTED",
                                failure instanceof RejectedExecutionException
                                        ? "Runtime admission capacity is exhausted"
                                        : "Runtime task admission failed"
                        ),
                        now
                ),
                false,
                now
        ));
    }

    /**
     * 处理中断操作；优先通知本地 Lease Owner，否则原子提交跨节点中断状态与审计事实。
     *
     * <p>Store 以 task attempt 裁决首次请求和幂等重复请求，Submission Loop 不再自行拆分
     * 状态 CAS 与 Item 追加，避免进程退出后留下不可解释的半完成取消。</p>
     */
    private void processInterrupt(InterruptOperation operation) {
        try {
            operation.interruptionDecision().complete(resolveInterruption(operation.reason()));
        } catch (RuntimeException failure) {
            operation.interruptionDecision().completeExceptionally(failure);
        }
    }

    /**
     * 同步解析并提交一次 Thread 中断请求。
     *
     * @param reason 稳定中断原因
     * @return 已通知本地任务或持久化远端中断时返回 {@code true}
     */
    private boolean resolveInterruption(TaskAbortReason reason) {
        if (scheduler.interruptThread(threadId, reason)) {
            return true;
        }

        AgentTask active = stateStore.findActiveTaskForThread(threadId).orElse(null);
        if (active == null) {
            return false;
        }
        var now = clock.instant();
        TaskInterruptionOutcome outcome = stateStore.requestTaskInterruption(
                new TaskInterruptionRequest(
                        active.id(),
                        active.attempt(),
                        new ItemWrite(
                                UUID.randomUUID(),
                                AgentItemType.TASK_CANCELLATION_REQUESTED,
                                EventPayloads.cancellationRequested(reason, "SUBMISSION_LOOP"),
                                now
                        )
                )
        );
        boolean requested = outcome != TaskInterruptionOutcome.LOST_RACE;
        if (outcome == TaskInterruptionOutcome.REQUESTED) {
            LOGGER.warn(
                    "infinity.agent.task.remote_cancellation_requested",
                    active.threadId(),
                    active.turnId(),
                    active.id(),
                    "reason=" + reason.name()
            );
        }
        return requested;
    }
    /**
     * 停止分发器，并让队列中尚未处理的操作以异常完成。
     *
     * <p>关闭操作幂等；已经进入调度器的任务由调度器自身负责中断和收尾。</p>
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        queue.offer(StopOperation.INSTANCE);
        dispatcher.shutdownNow();
        Operation operation;
        while ((operation = queue.poll()) != null) {
            operation.fail(new IllegalStateException("submission loop closed"));
        }
    }

    /**
     * 等待提交操作完成，并保留其 Runtime 异常类型。
     *
     * @param decision 提交或中断决策完成信号
     * @param <T> 结果类型
     * @return 操作结果
     */
    private static <T> T awaitDecision(CompletableFuture<T> decision) {
        try {
            return decision.join();
        } catch (CompletionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw failure;
        }
    }

    /**
     * Thread 级提交循环能够处理的封闭操作集合。
     */
    private sealed interface Operation permits SubmitOperation, InterruptOperation, StopOperation {
        /**
         * 当分发器关闭时通知等待方；无返回值的停止操作保持空实现。
         *
         * @param failure 关闭或分发异常
         */
        void fail(RuntimeException failure);
    }

    /**
     * 封装一次用户输入提交及其异步回复。
     */
    private record SubmitOperation(
            RunTurnCommand command,
            CompletableFuture<SubmissionReceipt> submissionDecision
    ) implements Operation {
        /**
         * 在提交循环关闭或分发失败时完成异常结果。
         *
         * @param failure 分发异常
         */
        @Override
        public void fail(RuntimeException failure) {
            submissionDecision.completeExceptionally(failure);
        }
    }

    /**
     * 封装一次 Thread 中断请求及其异步回复。
     */
    private record InterruptOperation(
            TaskAbortReason reason,
            CompletableFuture<Boolean> interruptionDecision
    ) implements Operation {
        /**
         * 在中断操作无法分发时完成异常结果。
         *
         * @param failure 分发异常
         */
        @Override
        public void fail(RuntimeException failure) {
            interruptionDecision.completeExceptionally(failure);
        }
    }

    /**
     * 用于唤醒并终止分发循环的内部哨兵操作。
     */
    private enum StopOperation implements Operation {
        /** 唯一停止哨兵实例。 */
        INSTANCE;

        /**
         * 停止哨兵没有调用方等待结果，因此关闭清理时无需传播异常。
         *
         * @param failure 分发器关闭异常
         */
        @Override
        public void fail(RuntimeException failure) {
            // Stop 只负责唤醒 queue.take，没有对应 Future，也没有需要失败的调用方。
        }
    }
}
