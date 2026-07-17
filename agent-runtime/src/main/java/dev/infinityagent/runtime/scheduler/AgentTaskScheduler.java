package dev.infinityagent.runtime.scheduler;

import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.api.RunTurnResult;
import dev.infinityagent.runtime.cancellation.CancellationTokenSource;
import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.config.AgentHarnessConfig;
import dev.infinityagent.runtime.exception.TaskLeaseUnavailableException;
import dev.infinityagent.runtime.harness.AgentHarness;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.domain.task.TaskStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 负责有界任务准入、执行租约、心跳、中断升级和并发资源回收。
 */
public final class AgentTaskScheduler implements AutoCloseable {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(AgentTaskScheduler.class);
    private static final Set<TaskStatus> INTERRUPTIBLE = Set.of(
            TaskStatus.CREATED,
            TaskStatus.QUEUED,
            TaskStatus.RUNNING,
            TaskStatus.RECOVERING
    );

    private final AgentStateStore stateStore;
    private final AgentHarness harness;
    private final Clock clock;
    private final Duration leaseDuration;
    private final Duration gracefulCancellationTimeout;
    private final String schedulerId;
    private final Semaphore executionCapacity;
    private final Semaphore admissionSlots;
    private final ExecutorService taskExecutor;
    private final ScheduledExecutorService heartbeatExecutor;
    private final Map<UUID, RunningTask> runningByTask = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> runningByThread = new ConcurrentHashMap<>();
    private final Object admissionLock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * 使用 V3 Runtime 配置创建生产调度器。
     *
     * @param stateStore 持久化状态端口
     * @param harness 任务生命周期外壳
     * @param clock 统一时钟
     * @param config 调度容量、租约和中断配置
     */
    public AgentTaskScheduler(
            AgentStateStore stateStore,
            AgentHarness harness,
            Clock clock,
            AgentHarnessConfig config
    ) {
        this(
                stateStore,
                harness,
                clock,
                config.taskLeaseDuration(),
                config.gracefulCancellationTimeout(),
                config.maxConcurrentTasks(),
                config.submissionQueueCapacity(),
                "scheduler-" + UUID.randomUUID(),
                Executors.newVirtualThreadPerTaskExecutor(),
                Executors.newSingleThreadScheduledExecutor(
                        Thread.ofPlatform().name("infinity-agent-heartbeat", 0).factory()
                )
        );
    }

    /**
     * 创建可注入执行器和稳定调度器标识的调度器，供确定性测试使用。
     *
     * @param stateStore 持久化状态端口
     * @param harness 任务生命周期外壳
     * @param clock 统一时钟
     * @param leaseDuration 单次租约有效期
     * @param gracefulCancellationTimeout 协作式取消宽限期
     * @param maxConcurrentTasks 最大并发执行数
     * @param submissionQueueCapacity 最大等待队列容量
     * @param schedulerId 当前调度器实例标识
     * @param taskExecutor 任务执行器
     * @param heartbeatExecutor 租约心跳执行器
     */
    AgentTaskScheduler(
            AgentStateStore stateStore,
            AgentHarness harness,
            Clock clock,
            Duration leaseDuration,
            Duration gracefulCancellationTimeout,
            int maxConcurrentTasks,
            int submissionQueueCapacity,
            String schedulerId,
            ExecutorService taskExecutor,
            ScheduledExecutorService heartbeatExecutor
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.harness = Objects.requireNonNull(harness, "harness must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.leaseDuration = requirePositive(leaseDuration, "leaseDuration");
        this.gracefulCancellationTimeout = requirePositive(
                gracefulCancellationTimeout,
                "gracefulCancellationTimeout"
        );
        this.schedulerId = Objects.requireNonNull(schedulerId, "schedulerId must not be null");
        this.taskExecutor = Objects.requireNonNull(taskExecutor, "taskExecutor must not be null");
        this.heartbeatExecutor = Objects.requireNonNull(
                heartbeatExecutor,
                "heartbeatExecutor must not be null"
        );
        if (maxConcurrentTasks < 1 || submissionQueueCapacity < 1) {
            throw new IllegalArgumentException("scheduler capacities must be positive");
        }
        this.executionCapacity = new Semaphore(maxConcurrentTasks, true);
        this.admissionSlots = new Semaphore(maxConcurrentTasks + submissionQueueCapacity, true);
    }

    /**
     * 把任务提交到有界调度器，并返回可观察的任务句柄。
     *
     * <p>准入成功后先取得持久化 Lease，再启动心跳并提交执行器。任一步失败都会
     * 对称释放本地槽位和持久化 Lease，避免“任务未运行但永久占有所有权”。</p>
     *
     * @param taskId 待调度任务标识
     * @return 本地任务句柄；重复提交同一任务时返回已有句柄
     */
    public TaskHandle submit(UUID taskId) {
        Objects.requireNonNull(taskId, "taskId must not be null");
        ensureOpen();
        RunningTask existing = runningByTask.get(taskId);
        if (existing != null) {
            return existing.handle;
        }

        AgentTask task = stateStore.findTask(taskId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown task: " + taskId));
        synchronized (admissionLock) {
            ensureOpen();
            existing = runningByTask.get(taskId);
            if (existing != null) {
                return existing.handle;
            }
            UUID activeTaskId = runningByThread.get(task.threadId());
            if (activeTaskId != null) {
                throw new IllegalStateException(
                        "Thread already has an active task: " + task.threadId()
                );
            }
            // admissionSlots 同时限制“正在运行 + 等待执行”的总量，防止虚拟线程
            // 创建速度超过下游模型、数据库和工具执行能力而形成无界内存队列。
            if (!admissionSlots.tryAcquire()) {
                throw new RejectedExecutionException("Infinity Agent submission queue is full");
            }

            Instant now = clock.instant();
            // 本地内存去重只能约束当前 JVM；跨节点唯一执行权由持久化 Lease 决定。
            boolean leased = stateStore.tryAcquireTaskLease(
                    task.id(),
                    schedulerId,
                    now,
                    leaseExpiresAt(now)
            );
            if (!leased) {
                admissionSlots.release();
                throw new TaskLeaseUnavailableException(
                        "Task lease is owned by another scheduler: " + task.id()
                );
            }

            CancellationTokenSource cancellation = new CancellationTokenSource();
            CompletableFuture<RunTurnResult> completion = new CompletableFuture<>();
            TaskHandle handle = TaskHandle.local(taskId, completion);
            RunningTask running = new RunningTask(task, cancellation, completion, handle);
            running.leaseAcquired = true;
            runningByTask.put(taskId, running);
            runningByThread.put(task.threadId(), taskId);
            try {
                // 排队等待也是持久化任务所有权的一部分。必须先启动租约心跳，再提交到执行器，
                // 避免任务因本地容量不足合法排队时，被其他 JVM 误判为失效任务并重复恢复。
                running.heartbeat = scheduleHeartbeat(running);
                running.future = taskExecutor.submit(() -> startAndExecute(running));
            } catch (RuntimeException rejected) {
                cleanupRejectedAdmission(running);
                throw rejected;
            }

            LOGGER.info(
                    "infinity.agent.task.admitted",
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    "schedulerId=" + schedulerId
            );
            return handle;
        }
    }
    /**
     * 提交任务并同步等待执行结果。
     *
     * @param taskId 待调度任务标识
     * @return 任务终态结果
     */
    public RunTurnResult submitAndWait(UUID taskId) {
        return await(submit(taskId), taskId);
    }

    /**
     * 请求中断指定执行单元。
     *
     * <p>本节点持有任务时采用“持久化 INTERRUPTING → 协作式取消 → 超时强制终止”；
     * 非 Lease Owner 只写持久化中断状态，由真正执行节点的心跳观察并执行本地取消。</p>
     *
     * @param taskId 任务标识
     * @param reason 中断原因
     * @return 找到可中断任务或任务已在中断中时返回 {@code true}
     */
    public boolean interrupt(UUID taskId, TaskAbortReason reason) {
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(reason, "reason must not be null");
        RunningTask running = runningByTask.get(taskId);
        if (running == null) {
            // 当前节点不是 Lease Owner 时只持久化 INTERRUPTING。真正的执行节点会在
            // 心跳中观察到该状态，再把它转换成本地取消信号。
            AgentTask task = stateStore.findTask(taskId).orElse(null);
            if (task == null || task.status().isTerminal()) {
                return false;
            }
            if (task.status() == TaskStatus.INTERRUPTING) {
                return true;
            }
            boolean marked = stateStore.compareAndSetTaskStatus(
                    taskId,
                    INTERRUPTIBLE,
                    TaskStatus.INTERRUPTING,
                    clock.instant()
            );
            if (marked) {
                LOGGER.warn(
                        "infinity.agent.task.remote_cancellation_requested",
                        task.threadId(),
                        task.turnId(),
                        task.id(),
                        "reason=" + reason.name()
                );
            }
            return marked;
        }

        // 本地任务先写 durable INTERRUPTING，再触发进程内令牌。即使此节点随后崩溃，
        // 恢复扫描仍能识别未完成的中断请求。
        stateStore.compareAndSetTaskStatus(
                taskId,
                INTERRUPTIBLE,
                TaskStatus.INTERRUPTING,
                clock.instant()
        );
        running.cancellation.cancel(reason);
        LOGGER.warn(
                "infinity.agent.task.cancellation_requested",
                running.task.threadId(),
                running.task.turnId(),
                running.task.id(),
                "reason=" + reason.name()
        );

        try {
            // 先给予 SessionTask 和 Tool 协作式清理窗口；超时后再取消 Future 并由
            // Harness 关闭工具派发边界，避免无限等待不响应中断的实现。
            running.completion.get(
                    gracefulCancellationTimeout.toMillis(),
                    TimeUnit.MILLISECONDS
            );
        } catch (TimeoutException timeout) {
            forceAbort(running, reason);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            forceAbort(running, reason);
        } catch (ExecutionException ignored) {
            // Worker 已经完成终态写入，或通过完成 Future 暴露了执行异常，此处不重复终结。
        }
        return true;
    }

    /**
     * 请求中断指定 Thread 当前的活动任务。
     *
     * @param threadId 会话标识
     * @param reason 中断原因
     * @return 找到活动任务并请求中断时返回 {@code true}
     */
    public boolean interruptThread(UUID threadId, TaskAbortReason reason) {
        UUID localTaskId = runningByThread.get(threadId);
        if (localTaskId != null) {
            return interrupt(localTaskId, reason);
        }
        return stateStore.findActiveTaskForThread(threadId)
                .map(AgentTask::id)
                .map(taskId -> interrupt(taskId, reason))
                .orElse(false);
    }
    /**
     * 查询当前 Runtime 实例持有的活动任务。
     *
     * @param threadId 会话标识
     * @return 本地活动任务；跨节点任务不会在此返回
     */
    public Optional<ActiveTaskHandle> activeTaskForThread(UUID threadId) {
        UUID taskId = runningByThread.get(threadId);
        if (taskId == null) {
            return Optional.empty();
        }
        RunningTask running = runningByTask.get(taskId);
        if (running == null) {
            return Optional.empty();
        }
        return Optional.of(new ActiveTaskHandle(taskId, running.task.turnId(), running.handle));
    }
    /**
     * 判断当前调度器实例是否持有指定任务。
     *
     * @param taskId 任务标识
     * @return 本节点正在跟踪该任务时返回 {@code true}
     */
    public boolean isRunning(UUID taskId) {
        return runningByTask.containsKey(taskId);
    }

    /**
     * 返回当前调度器实例标识，用于任务 Lease 所有权。
     *
     * @return 调度器实例标识
     */
    public String schedulerId() {
        return schedulerId;
    }

    /**
     * 根据当前时间计算下一次任务 Lease 到期时间。
     *
     * @param now 当前时间
     * @return 租约到期时间
     */
    public Instant leaseExpiresAt(Instant now) {
        return Objects.requireNonNull(now, "now must not be null").plus(leaseDuration);
    }
    /**
     * 在恢复扫描发现无人持有的中断任务时补写最终 ABORTED 状态。
     *
     * @param taskId 中断中的任务标识
     * @param reason 恢复阶段使用的中断原因
     * @return 补偿后的任务结果
     */
    public RunTurnResult finalizeAbandonedInterruption(UUID taskId, TaskAbortReason reason) {
        return harness.forceAbort(taskId, reason);
    }

    /**
     * 在获得本地执行容量后进入 Harness，并在唯一出口释放所有调度资源。
     */
    private void startAndExecute(RunningTask running) {
        RunTurnResult result = null;
        Throwable failure = null;
        try {
            acquireExecutionCapacity(running);
            // 任务在本地排队期间也可能被中断。获得执行容量后再次检查，确保不会
            // 启动一个已经进入 INTERRUPTING 的 Harness。
            if (running.cancellation.isCancellationRequested()) {
                result = harness.forceAbort(
                        running.task.id(),
                        running.cancellation.reason().orElse(TaskAbortReason.USER_INTERRUPTED)
                );
                return;
            }

            result = harness.execute(running.task.id(), running.cancellation);
        } catch (CancellationRequestedException cancelled) {
            result = harness.forceAbort(
                    running.task.id(),
                    running.cancellation.reason().orElse(TaskAbortReason.USER_INTERRUPTED)
            );
        } catch (Throwable unexpected) {
            failure = unexpected;
            LOGGER.error(
                    "infinity.agent.task.scheduler_failure",
                    running.task.threadId(),
                    running.task.turnId(),
                    running.task.id(),
                    unexpected
            );
        } finally {
            finish(running, result, failure);
        }
    }

    /**
     * 可取消地等待本地执行容量。
     */
    private void acquireExecutionCapacity(RunningTask running) {
        while (true) {
            running.cancellation.throwIfCancellationRequested();
            try {
                if (executionCapacity.tryAcquire(100, TimeUnit.MILLISECONDS)) {
                    running.capacityAcquired = true;
                    return;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                running.cancellation.throwIfCancellationRequested();
                throw new IllegalStateException("Interrupted while waiting for task capacity", interrupted);
            }
        }
    }

    /**
     * 周期续租并把跨节点状态变化转换为本地取消信号。
     */
    private ScheduledFuture<?> scheduleHeartbeat(RunningTask running) {
        long intervalMillis = Math.max(leaseDuration.toMillis() / 3L, 100L);
        return heartbeatExecutor.scheduleAtFixedRate(() -> {
            if (running.finished.get()) {
                return;
            }
            Instant now = clock.instant();
            if (observeDurableTerminalOrInterruption(running, now)) {
                return;
            }
            // 先读取 durable 终态/中断，再续租，避免已经被其他控制面中断的任务
            // 因本节点持续续租而永远无法进入终结流程。
            boolean renewed = stateStore.renewTaskLease(
                    running.task.id(),
                    schedulerId,
                    now,
                    leaseExpiresAt(now)
            );
            if (renewed) {
                return;
            }
            stateStore.compareAndSetTaskStatus(
                    running.task.id(),
                    INTERRUPTIBLE,
                    TaskStatus.INTERRUPTING,
                    now
            );
            running.cancellation.cancel(TaskAbortReason.LEASE_LOST);
            LOGGER.warn(
                    "infinity.agent.task.lease_lost",
                    running.task.threadId(),
                    running.task.turnId(),
                    running.task.id(),
                    "schedulerId=" + schedulerId
            );
            heartbeatExecutor.schedule(
                    () -> {
                        if (!running.finished.get()) {
                            forceAbort(running, TaskAbortReason.LEASE_LOST);
                        }
                    },
                    gracefulCancellationTimeout.toMillis(),
                    TimeUnit.MILLISECONDS
            );
        }, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
    }

    /**
     * 观察其他控制面实例写入的中断状态。
     *
     * <p>数据库状态是跨 JVM 的中断信号。心跳轮询会把该状态转换成本地协作式取消令牌；
     * 如果任务忽略取消请求，则继续使用与本地中断一致的强制终止升级流程。</p>
     */
    private boolean observeDurableTerminalOrInterruption(RunningTask running, Instant now) {
        AgentTask durable = stateStore.findTask(running.task.id()).orElse(null);
        if (durable == null) {
            return false;
        }
        if (durable.status().isTerminal()) {
            running.cancellation.cancel(TaskAbortReason.REMOTE_INTERRUPTED);
            forceAbort(running, TaskAbortReason.REMOTE_INTERRUPTED);
            return true;
        }
        if (durable.status() != TaskStatus.INTERRUPTING
                || running.cancellation.isCancellationRequested()) {
            return false;
        }

        running.cancellation.cancel(TaskAbortReason.REMOTE_INTERRUPTED);
        LOGGER.warn(
                "infinity.agent.task.remote_cancellation_observed",
                running.task.threadId(),
                running.task.turnId(),
                running.task.id(),
                "schedulerId=" + schedulerId + " observedAt=" + now
        );
        heartbeatExecutor.schedule(
                () -> {
                    if (!running.finished.get()) {
                        forceAbort(running, TaskAbortReason.REMOTE_INTERRUPTED);
                    }
                },
                gracefulCancellationTimeout.toMillis(),
                TimeUnit.MILLISECONDS
        );
        return false;
    }

    /**
     * 回滚任务提交过程中已经取得的所有资源。
     *
     * @param running 尚未进入稳定执行态的本地任务
     */
    private void cleanupRejectedAdmission(RunningTask running) {
        if (running.heartbeat != null) {
            running.heartbeat.cancel(false);
        }
        runningByTask.remove(running.task.id(), running);
        runningByThread.remove(running.task.threadId(), running.task.id());
        if (running.leaseAcquired) {
            stateStore.releaseTaskLease(running.task.id(), schedulerId, clock.instant());
            running.leaseAcquired = false;
        }
        admissionSlots.release();
    }

    /**
     * 中断本地执行线程，并委托 Harness 以 CAS 方式写入稳定终态。
     */
    private void forceAbort(RunningTask running, TaskAbortReason reason) {
        Future<?> future = running.future;
        if (future != null) {
            future.cancel(true);
        }
        RunTurnResult forced = harness.forceAbort(running.task.id(), reason);
        finish(running, forced, null);
    }

    /**
     * 在暴露完成结果前释放任务所有权，消除“任务已完成但仍显示活动”的竞态窗口。
     */
    private void finish(RunningTask running, RunTurnResult result, Throwable failure) {
        if (!running.finished.compareAndSet(false, true)) {
            return;
        }
        if (running.heartbeat != null) {
            running.heartbeat.cancel(false);
        }
        if (running.leaseAcquired) {
            stateStore.releaseTaskLease(running.task.id(), schedulerId, clock.instant());
        }
        synchronized (admissionLock) {
            runningByTask.remove(running.task.id(), running);
            runningByThread.remove(running.task.threadId(), running.task.id());
        }
        if (running.capacityAcquired) {
            executionCapacity.release();
        }
        admissionSlots.release();

        if (failure == null) {
            running.completion.complete(Objects.requireNonNull(result, "result must not be null"));
        } else {
            running.completion.completeExceptionally(failure);
        }
    }

    /**
     * 等待本地任务 Future，并将受检异常转换为 Runtime 稳定异常。
     *
     * @param handle 本地任务句柄
     * @param taskId 任务标识
     * @return 任务终态结果
     */
    private static RunTurnResult await(TaskHandle handle, UUID taskId) {
        try {
            return handle.completion().get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for task " + taskId, interrupted);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("Task execution failed: " + taskId, cause);
        }
    }

    /**
     * 拒绝在调度器关闭后继续提交或中断任务。
     */
    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("AgentTaskScheduler is closed");
        }
    }
    /**
     * 中断所有本地任务并关闭心跳和任务执行器。
     *
     * <p>该方法幂等；实际任务终态仍由 Harness 的持久化 CAS 决定。</p>
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        for (RunningTask running : new ArrayList<>(runningByTask.values())) {
            interrupt(running.task.id(), TaskAbortReason.SHUTDOWN);
        }
        heartbeatExecutor.shutdownNow();
        taskExecutor.shutdownNow();
    }

    /**
     * 校验调度相关时长必须为正值。
     *
     * @param duration 待校验时长
     * @param field 字段名称
     * @return 原始时长
     */
    private static Duration requirePositive(Duration duration, String field) {
        Objects.requireNonNull(duration, field + " must not be null");
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return duration;
    }

    /**
     * 保存一个由当前调度器实例持有的任务及其本地资源。
     *
     * <p>该对象不替代持久化任务状态；它只关联取消令牌、Future、心跳和容量槽位。</p>
     */
    private static final class RunningTask {
        private final AgentTask task;
        private final CancellationTokenSource cancellation;
        private final CompletableFuture<RunTurnResult> completion;
        private final TaskHandle handle;
        private final AtomicBoolean finished = new AtomicBoolean();
        private volatile Future<?> future;
        private volatile ScheduledFuture<?> heartbeat;
        private volatile boolean capacityAcquired;
        private volatile boolean leaseAcquired;

        /**
         * 创建本地运行任务包装对象。
         *
         * @param task 持久化任务快照
         * @param cancellation 本地取消令牌
         * @param completion 终态完成信号
         * @param handle 对外任务句柄
         */
        private RunningTask(
                AgentTask task,
                CancellationTokenSource cancellation,
                CompletableFuture<RunTurnResult> completion,
                TaskHandle handle
        ) {
            this.task = task;
            this.cancellation = cancellation;
            this.completion = completion;
            this.handle = handle;
        }
    }
}
