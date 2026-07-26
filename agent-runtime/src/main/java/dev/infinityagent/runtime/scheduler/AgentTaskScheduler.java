package dev.infinityagent.runtime.scheduler;

import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.api.RunTurnResult;
import dev.infinityagent.runtime.cancellation.CancellationTokenSource;
import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.config.AgentHarnessConfig;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.exception.TaskLeaseUnavailableException;
import dev.infinityagent.runtime.harness.AgentHarness;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.store.ItemWrite;
import dev.infinityagent.runtime.store.TaskInterruptionOutcome;
import dev.infinityagent.runtime.store.TaskInterruptionRequest;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.transcript.AgentItemType;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
    private final TaskCompletionListener completionListener;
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
        this(stateStore, harness, clock, config, TaskCompletionListener.noop());
    }

    /**
     * 使用 Runtime 配置和 Thread Idle 扩展创建生产调度器。
     *
     * @param stateStore 持久化状态端口
     * @param harness 任务生命周期外壳
     * @param clock 统一时钟
     * @param config 调度容量、租约和中断配置
     * @param completionListener 释放任务所有权后接收完成通知的扩展
     */
    public AgentTaskScheduler(
            AgentStateStore stateStore,
            AgentHarness harness,
            Clock clock,
            AgentHarnessConfig config,
            TaskCompletionListener completionListener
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
                ),
                completionListener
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
        this(
                stateStore,
                harness,
                clock,
                leaseDuration,
                gracefulCancellationTimeout,
                maxConcurrentTasks,
                submissionQueueCapacity,
                schedulerId,
                taskExecutor,
                heartbeatExecutor,
                TaskCompletionListener.noop()
        );
    }

    /**
     * 创建可注入完整执行资源和完成监听器的调度器。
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
     * @param completionListener 释放任务所有权后的完成扩展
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
            ScheduledExecutorService heartbeatExecutor,
            TaskCompletionListener completionListener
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
        this.completionListener = Objects.requireNonNull(
                completionListener,
                "completionListener must not be null"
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
                    task.attempt(),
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
                cleanupRejectedAdmission(running, rejected);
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
     * <p>本节点持有任务时采用“原子持久化 INTERRUPTING 与取消请求 Item → 协作式取消 →
     * 超时强制终止”；非 Lease Owner 提交相同原子命令，由真正执行节点的心跳观察状态并
     * 执行本地取消。重复请求保持幂等，不会追加第二条审计事实。</p>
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
            // 当前节点不是 Lease Owner 时原子持久化 INTERRUPTING 与取消审计事实。
            // 真正的执行节点会在心跳中观察到该状态，再把它转换成本地取消信号。
            AgentTask task = stateStore.findTask(taskId).orElse(null);
            if (task == null || task.status().isTerminal()) {
                return false;
            }
            TaskInterruptionOutcome outcome = persistInterruptionRequest(
                    task,
                    reason,
                    "REMOTE_CONTROL_PLANE",
                    clock.instant()
            );
            if (outcome == TaskInterruptionOutcome.REQUESTED) {
                LOGGER.warn(
                        "infinity.agent.task.remote_cancellation_requested",
                        task.threadId(),
                        task.turnId(),
                        task.id(),
                        "reason=" + reason.name()
                );
            }
            return outcome != TaskInterruptionOutcome.LOST_RACE;
        }

        // 本地任务先原子写入 durable INTERRUPTING 与审计 Item，再触发进程内令牌。
        // 即使此节点随后崩溃，恢复扫描也不会观察到缺少取消事实的半完成状态。
        TaskInterruptionOutcome outcome = persistInterruptionRequest(
                running.task,
                reason,
                "LOCAL_SCHEDULER",
                clock.instant()
        );
        running.cancellation.cancel(reason);
        if (outcome == TaskInterruptionOutcome.REQUESTED) {
            LOGGER.warn(
                    "infinity.agent.task.cancellation_requested",
                    running.task.threadId(),
                    running.task.turnId(),
                    running.task.id(),
                    "reason=" + reason.name()
            );
        }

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
            try {
                result = harness.forceAbort(
                        running.task.id(),
                        running.cancellation.reason().orElse(TaskAbortReason.USER_INTERRUPTED)
                );
            } catch (Throwable abortFailure) {
                // 协作式取消已经被 SessionTask 观察，但 Harness 终态事务仍可能因数据库
                // 故障失败。此时必须把真实异常交给 completion，不能落入 result/failure
                // 均为空的模糊状态，也不能阻止 finally 回收本地调度资源。
                failure = abortFailure;
                LOGGER.error(
                        "infinity.agent.task.abort_finalization_failed",
                        running.task.threadId(),
                        running.task.turnId(),
                        running.task.id(),
                        abortFailure
                );
            }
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
            try {
                heartbeat(running);
            } catch (RuntimeException heartbeatFailure) {
                // ScheduledExecutorService 会在周期任务抛异常后永久停止后续调度。
                // 续租状态未知时本节点不能继续产生副作用，因此按失去租约触发取消升级。
                handleHeartbeatFailure(running, heartbeatFailure);
            }
        }, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
    }

    /**
     * 执行一次持久化状态观察和任务租约续期。
     *
     * @param running 当前节点持有的任务
     */
    private void heartbeat(RunningTask running) {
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
                running.task.attempt(),
                schedulerId,
                now,
                leaseExpiresAt(now)
        );
        if (renewed) {
            return;
        }
        requestLeaseLostCancellation(running, now, "LEASE_RENEWAL_REJECTED");
    }

    /**
     * 把心跳存储异常转换为租约不确定状态，并停止当前节点继续执行任务。
     *
     * @param running 当前节点持有的任务
     * @param heartbeatFailure 心跳读写持久化状态时发生的异常
     */
    private void handleHeartbeatFailure(RunningTask running, RuntimeException heartbeatFailure) {
        if (running.finished.get() || running.cancellation.isCancellationRequested()) {
            return;
        }
        LOGGER.error(
                "infinity.agent.task.heartbeat_failed",
                running.task.threadId(),
                running.task.turnId(),
                running.task.id(),
                heartbeatFailure
        );
        requestLeaseLostCancellation(running, clock.instant(), "HEARTBEAT_STORE_FAILURE");
    }

    /**
     * 请求租约丢失取消，并在宽限期后升级为强制中断。
     */
    private void requestLeaseLostCancellation(RunningTask running, Instant now, String cause) {
        if (!running.leaseLossEscalationStarted.compareAndSet(false, true)) {
            return;
        }
        try {
            persistInterruptionRequest(
                    running.task,
                    TaskAbortReason.LEASE_LOST,
                    "LEASE_MONITOR",
                    now
            );
        } catch (RuntimeException ignored) {
            // 数据库故障时可能无法原子写入中断状态与审计事实，但本地仍必须立即停止副作用。
            // 后续恢复由 attempt fencing 和过期 Lease 阻止旧执行者覆盖新执行者。
        }
        running.cancellation.cancel(TaskAbortReason.LEASE_LOST);
        LOGGER.warn(
                "infinity.agent.task.lease_lost",
                running.task.threadId(),
                running.task.turnId(),
                running.task.id(),
                "schedulerId=" + schedulerId + " cause=" + cause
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
    }

    /**
     * 通过 Store 的统一原子入口记录中断状态与取消请求审计事实。
     *
     * @param task 中断目标任务快照
     * @param reason 稳定中断原因
     * @param source 不包含用户数据的稳定请求来源
     * @param now 请求时间
     * @return Store 对首次、重复或失去裁决权的判断
     */
    private TaskInterruptionOutcome persistInterruptionRequest(
            AgentTask task,
            TaskAbortReason reason,
            String source,
            Instant now
    ) {
        return stateStore.requestTaskInterruption(new TaskInterruptionRequest(
                task.id(),
                task.attempt(),
                new ItemWrite(
                        UUID.randomUUID(),
                        AgentItemType.TASK_CANCELLATION_REQUESTED,
                        EventPayloads.cancellationRequested(reason, source),
                        now
                )
        ));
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
    private void cleanupRejectedAdmission(RunningTask running, RuntimeException admissionFailure) {
        // 执行器尚未接管任务，但心跳可能已经启动；先关闭本地生命周期可以阻止
        // 并发心跳在回滚期间继续续租或触发中断升级。
        running.finished.set(true);
        if (running.heartbeat != null) {
            running.heartbeat.cancel(false);
        }
        try {
            // Lease 释放属于尽力清理：失败时由持久化到期时间重新开放所有权。它不能
            // 阻断 JVM 内 map、准入槽位和 completion 的清理，否则一次数据库故障会
            // 永久耗尽本节点容量。
            releaseLeaseBestEffort(
                    running,
                    "infinity.agent.task.admission_lease_release_failed"
            );
        } finally {
            runningByTask.remove(running.task.id(), running);
            runningByThread.remove(running.task.threadId(), running.task.id());
            admissionSlots.release();
            running.completion.completeExceptionally(admissionFailure);
        }
    }

    /**
     * 中断本地执行线程，并委托 Harness 以 CAS 方式写入稳定终态。
     *
     * <p>即使 Harness 因数据库故障无法持久化中断终态，也必须取消执行 Future 并
     * 完成本地资源回收。该失败通过 completion 暴露，持久化状态由 Lease 到期后的
     * 恢复流程重新裁决。</p>
     */
    private void forceAbort(RunningTask running, TaskAbortReason reason) {
        RunTurnResult forced = null;
        Throwable failure = null;
        try {
            // 先让 Harness 关闭 Tool Dispatch Boundary 并持久化 RUNNING → UNKNOWN，
            // 再中断执行线程，防止晚到成功抢先覆盖工具账本终态。
            forced = harness.forceAbort(running.task.id(), reason);
        } catch (Throwable abortFailure) {
            failure = abortFailure;
            LOGGER.error(
                    "infinity.agent.task.abort_finalization_failed",
                    running.task.threadId(),
                    running.task.turnId(),
                    running.task.id(),
                    abortFailure
            );
        } finally {
            // Future 取消与本地 finish 不能依赖 Harness 成功。否则持久化服务短暂失败
            // 会让不合作的模型或工具线程继续运行，并泄漏本地并发槽位和活动任务映射。
            Future<?> future = running.future;
            if (future != null) {
                future.cancel(true);
            }
            finish(running, forced, failure);
        }
    }

    /**
     * 在暴露完成结果前清理本地任务所有权，消除“任务已完成但仍显示活动”的竞态窗口。
     *
     * <p>持久化 Lease 释放失败不会覆盖 Harness 已经写入的业务终态，也不会改变
     * completion 的成功或失败结果；过期 Lease 由恢复扫描按持久化状态处理。</p>
     */
    private void finish(RunningTask running, RunTurnResult result, Throwable failure) {
        if (!running.finished.compareAndSet(false, true)) {
            return;
        }
        if (running.heartbeat != null) {
            running.heartbeat.cancel(false);
        }
        try {
            releaseLeaseBestEffort(
                    running,
                    "infinity.agent.task.completion_lease_release_failed"
            );
        } finally {
            // 本地资源清理不依赖数据库可用性。completion 最后完成，保证调用方观察到
            // 结果时活动映射和并发槽位已经释放。
            synchronized (admissionLock) {
                runningByTask.remove(running.task.id(), running);
                runningByThread.remove(running.task.threadId(), running.task.id());
            }
            if (running.capacityAcquired) {
                executionCapacity.release();
            }
            admissionSlots.release();

            if (failure == null) {
                RunTurnResult completedResult = Objects.requireNonNull(
                        result,
                        "result must not be null"
                );
                // Thread Idle 扩展只能在活动映射、Lease 和容量全部释放后运行，
                // 否则 Goal continuation 创建的新 Turn 会被旧任务的本地占用误拒绝。
                if (completedResult.taskStatus() == TaskStatus.COMPLETED) {
                    try {
                        completionListener.onTaskCompleted(running.task, completedResult);
                    } catch (RuntimeException listenerFailure) {
                        LOGGER.warn(
                                "infinity.agent.task.completion_listener_failed",
                                running.task.threadId(),
                                running.task.turnId(),
                                running.task.id(),
                                "errorType=" + listenerFailure.getClass().getSimpleName()
                        );
                    }
                }
                running.completion.complete(completedResult);
            } else {
                running.completion.completeExceptionally(failure);
            }
        }
    }

    /**
     * 尝试释放当前调度器持有的持久化 Lease，并把失败降级为可观测事件。
     *
     * <p>该方法只清理所有权元数据，不修改 Task、Turn 或 Thread 业务终态。释放失败时
     * 保留数据库中的 Lease 到期时间，由恢复扫描在到期后重新裁决，调用方仍须继续
     * 清理 JVM 内资源。</p>
     *
     * @param running 当前调度器持有的本地任务
     * @param failureEvent Lease 释放失败时使用的结构化事件名
     */
    private void releaseLeaseBestEffort(RunningTask running, String failureEvent) {
        if (!running.leaseAcquired) {
            return;
        }
        try {
            stateStore.releaseTaskLease(
                    running.task.id(), running.task.attempt(), schedulerId, clock.instant()
            );
        } catch (RuntimeException releaseFailure) {
            LOGGER.error(
                    failureEvent,
                    running.task.threadId(),
                    running.task.turnId(),
                    running.task.id(),
                    releaseFailure
            );
        } finally {
            // 标记只描述当前 JVM 是否还应再次尝试释放；数据库中未释放的 Lease 仍按
            // 自身 expires_at 到期，不能因本地重复清理而覆盖业务终态。
            running.leaseAcquired = false;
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
        private final AtomicBoolean leaseLossEscalationStarted = new AtomicBoolean();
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
