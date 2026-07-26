package dev.infinityagent.runtime.harness;

import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.api.RunTurnResult;
import dev.infinityagent.runtime.cancellation.CancellationTokenSource;
import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.cancellation.ToolAbortSummary;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.exception.FatalToolExecutionException;
import dev.infinityagent.runtime.exception.ApprovalRequiredException;
import dev.infinityagent.runtime.exception.MaximumStepsExceededException;
import dev.infinityagent.runtime.exception.ModelConfigurationDriftException;
import dev.infinityagent.runtime.exception.ModelResponseTerminatedException;
import dev.infinityagent.runtime.exception.ReconciliationRequiredException;
import dev.infinityagent.runtime.model.ModelInvocationRuntime;
import dev.infinityagent.runtime.compaction.ContextCompactionRuntime;
import dev.infinityagent.runtime.goal.GoalUsageTracker;
import dev.infinityagent.runtime.step.StepContextFactory;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.store.FinalResponseFinalization;
import dev.infinityagent.runtime.store.ItemWrite;
import dev.infinityagent.runtime.store.ModelResponseFailureFinalization;
import dev.infinityagent.runtime.store.TaskFinalization;
import dev.infinityagent.runtime.store.TaskFinalizationOutcome;
import dev.infinityagent.runtime.store.TaskInterruptionOutcome;
import dev.infinityagent.runtime.store.TaskInterruptionRequest;
import dev.infinityagent.runtime.store.TranscriptWrite;
import dev.infinityagent.runtime.tool.ToolCallRuntime;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.task.TaskKind;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.info.ModelInfoCatalog;
import dev.infinityagent.runtime.model.TurnModelSnapshotResolver;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 为所有 SessionTask 提供统一的启动、完成、失败、中断和对账生命周期外壳。
 */
public final class AgentHarness {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(AgentHarness.class);
    private static final String INTERRUPTION_MARKER =
            "<turn_aborted>\n"
                    + "用户主动中断了上一次执行。中断时正在运行的工具或命令可能仍在后台继续，"
                    + "也可能只完成了部分操作；请重新检查仓库和外部状态，不要假设它们已成功或完全停止。\n"
                    + "</turn_aborted>";
    private static final Set<TaskStatus> STARTABLE = Set.of(
            TaskStatus.CREATED,
            TaskStatus.QUEUED,
            TaskStatus.RECOVERING
    );
    private final AgentStateStore stateStore;
    private final StepContextFactory stepContextFactory;
    private final TurnModelSnapshotResolver modelSnapshotResolver;
    private final ModelInvocationRuntime modelRuntime;
    private final ToolCallRuntime toolRuntime;
    private final GoalUsageTracker goalUsageTracker;
    private final ContextCompactionRuntime compactionRuntime;
    private final TurnErrorListener turnErrorListener;
    private final Clock clock;
    private final Map<TaskKind, SessionTask> taskImplementations;
    private final Map<UUID, Object> finalizationLocks = new ConcurrentHashMap<>();
    /**
     * 创建统一任务生命周期外壳，并按任务类型建立不可变实现映射。
     *
     * @param stateStore 持久化状态端口
     * @param stepContextFactory 步骤快照工厂
     * @param modelInfoCatalog 当前节点模型目录
     * @param modelRuntime 模型调用运行时
     * @param toolRuntime 工具调用运行时
     * @param clock 统一时钟
     * @param tasks 已注册的 SessionTask 实现
     */
    public AgentHarness(
            AgentStateStore stateStore,
            StepContextFactory stepContextFactory,
            ModelInfoCatalog modelInfoCatalog,
            ModelInvocationRuntime modelRuntime,
            ToolCallRuntime toolRuntime,
            Clock clock,
            List<? extends SessionTask> tasks
    ) {
        this(
                stateStore,
                stepContextFactory,
                modelInfoCatalog,
                modelRuntime,
                toolRuntime,
                GoalUsageTracker.noop(),
                TurnErrorListener.noop(),
                ContextCompactionRuntime.noop(),
                clock,
                tasks
        );
    }

    /**
     * 创建带 Goal 使用量扩展的统一任务生命周期外壳。
     *
     * @param stateStore 持久化状态端口
     * @param stepContextFactory 步骤快照工厂
     * @param modelInfoCatalog 当前节点模型目录
     * @param modelRuntime 模型调用运行时
     * @param toolRuntime 工具调用运行时
     * @param goalUsageTracker Goal 使用量记录扩展
     * @param clock 统一时钟
     * @param tasks 已注册的 SessionTask 实现
     */
    public AgentHarness(
            AgentStateStore stateStore,
            StepContextFactory stepContextFactory,
            ModelInfoCatalog modelInfoCatalog,
            ModelInvocationRuntime modelRuntime,
            ToolCallRuntime toolRuntime,
            GoalUsageTracker goalUsageTracker,
            Clock clock,
            List<? extends SessionTask> tasks
    ) {
        this(
                stateStore,
                stepContextFactory,
                modelInfoCatalog,
                modelRuntime,
                toolRuntime,
                goalUsageTracker,
                TurnErrorListener.noop(),
                ContextCompactionRuntime.noop(),
                clock,
                tasks
        );
    }

    /**
     * 创建带 Goal 记账和 Turn Error 生命周期扩展的统一任务外壳。
     *
     * @param stateStore 持久化状态端口
     * @param stepContextFactory 步骤快照工厂
     * @param modelInfoCatalog 当前节点模型目录
     * @param modelRuntime 模型调用运行时
     * @param toolRuntime 工具调用运行时
     * @param goalUsageTracker Goal 使用量记录扩展
     * @param turnErrorListener Turn 错误终态扩展
     * @param clock 统一时钟
     * @param tasks 已注册的 SessionTask 实现
     */
    public AgentHarness(
            AgentStateStore stateStore,
            StepContextFactory stepContextFactory,
            ModelInfoCatalog modelInfoCatalog,
            ModelInvocationRuntime modelRuntime,
            ToolCallRuntime toolRuntime,
            GoalUsageTracker goalUsageTracker,
            TurnErrorListener turnErrorListener,
            Clock clock,
            List<? extends SessionTask> tasks
    ) {
        this(
                stateStore,
                stepContextFactory,
                modelInfoCatalog,
                modelRuntime,
                toolRuntime,
                goalUsageTracker,
                turnErrorListener,
                ContextCompactionRuntime.noop(),
                clock,
                tasks
        );
    }

    /**
     * 创建带 Goal、Turn Error 和 Context Compaction 扩展的统一任务外壳。
     *
     * @param stateStore 持久化状态端口
     * @param stepContextFactory 步骤快照工厂
     * @param modelInfoCatalog 当前节点模型目录
     * @param modelRuntime 模型调用运行时
     * @param toolRuntime 工具调用运行时
     * @param goalUsageTracker Goal 使用量记录扩展
     * @param turnErrorListener Turn 错误终态扩展
     * @param compactionRuntime 采样安全点上下文压缩扩展
     * @param clock 统一时钟
     * @param tasks 已注册的 SessionTask 实现
     */
    public AgentHarness(
            AgentStateStore stateStore,
            StepContextFactory stepContextFactory,
            ModelInfoCatalog modelInfoCatalog,
            ModelInvocationRuntime modelRuntime,
            ToolCallRuntime toolRuntime,
            GoalUsageTracker goalUsageTracker,
            TurnErrorListener turnErrorListener,
            ContextCompactionRuntime compactionRuntime,
            Clock clock,
            List<? extends SessionTask> tasks
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.stepContextFactory = Objects.requireNonNull(
                stepContextFactory,
                "stepContextFactory must not be null"
        );
        this.modelSnapshotResolver = new TurnModelSnapshotResolver(Objects.requireNonNull(
                modelInfoCatalog,
                "modelInfoCatalog must not be null"
        ));
        this.modelRuntime = Objects.requireNonNull(modelRuntime, "modelRuntime must not be null");
        this.toolRuntime = Objects.requireNonNull(toolRuntime, "toolRuntime must not be null");
        this.goalUsageTracker = Objects.requireNonNull(
                goalUsageTracker,
                "goalUsageTracker must not be null"
        );
        this.turnErrorListener = Objects.requireNonNull(
                turnErrorListener,
                "turnErrorListener must not be null"
        );
        this.compactionRuntime = Objects.requireNonNull(
                compactionRuntime,
                "compactionRuntime must not be null"
        );
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        Objects.requireNonNull(tasks, "tasks must not be null");
        Map<TaskKind, SessionTask> mapped = new EnumMap<>(TaskKind.class);
        for (SessionTask task : tasks) {
            SessionTask previous = mapped.put(task.kind(), task);
            if (previous != null) {
                throw new IllegalArgumentException("Duplicate SessionTask kind: " + task.kind());
            }
        }
        this.taskImplementations = Map.copyOf(mapped);
    }
    /**
     * 在统一生命周期外壳中执行指定任务。
     *
     * <p>该方法先使用持久化 CAS 抢占任务启动权，再把具体工作委派给对应的
     * {@link SessionTask}。任务完成、失败、中断和人工对账都通过同一组终态方法收口，
     * 从而保证并发完成与中断竞争时只产生一个持久化终态。</p>
     *
     * @param taskId 待执行的任务标识
     * @param cancellationSignal 协作式取消信号
     * @return 当前任务的稳定终态结果
     */
    public RunTurnResult execute(UUID taskId, CancellationSignal cancellationSignal) {
        Objects.requireNonNull(cancellationSignal, "cancellationSignal must not be null");
        AgentTask task = requireTask(taskId);
        AgentTurn turn = requireTurn(task.turnId());
        AgentThread thread = requireThread(task.threadId());
        SessionTask implementation = taskImplementations.get(task.kind());
        if (implementation == null) {
            throw new IllegalStateException("No SessionTask registered for " + task.kind());
        }

        // 任务启动权必须通过数据库 CAS 获取。CAS 失败意味着其他执行器已启动、
        // 中断或终结该任务，当前调用方只能读取最新状态，不能重复执行 SessionTask。
        if (!transitionToRunning(task, turn, thread, clock.instant())) {
            AgentTask current = requireTask(taskId);
            if (current.status() == TaskStatus.INTERRUPTING) {
                return abort(taskId, TaskAbortReason.USER_INTERRUPTED);
            }
            return currentResult(current, "", current.status().name());
        }

        // Harness 只管理生命周期，不承载具体 Agent Loop。通过不可变执行上下文把
        // 状态存储、步骤快照、模型运行时和工具运行时交给 SessionTask。
        TaskExecutionContext context = new TaskExecutionContext(
                task.id(),
                stateStore,
                stepContextFactory,
                modelSnapshotResolver,
                modelRuntime,
                toolRuntime,
                goalUsageTracker,
                compactionRuntime,
                clock
        );
        try {
            while (true) {
                SessionTaskResult result = implementation.run(context, cancellationSignal);
                // SessionTask 可能刚返回时才收到取消信号。终结前再次检查可以避免
                // “用户已中断，但任务仍写成成功”的完成/中断竞态。
                if (cancellationSignal.isCancellationRequested()) {
                    TaskAbortReason reason = cancellationReason(cancellationSignal);
                    implementation.abort(context, reason);
                    return abort(task.id(), reason);
                }
                RunTurnResult completed = complete(task.id(), result);
                if (completed != null) {
                    return completed;
                }
                // 成功终结事务与 Steer 入队共享 Thread 行锁。返回 null 表示终结事务
                // 观察到了新输入，SessionTask 必须回到下一采样安全点继续同一 Turn。
            }
        } catch (CancellationRequestedException cancelled) {
            TaskAbortReason reason = cancellationReason(cancellationSignal);
            implementation.abort(context, reason);
            return abort(task.id(), reason);
        } catch (ApprovalRequiredException pendingApproval) {
            // Approval Store 已经在同一事务中把 Task、Turn 与 Thread 推进到
            // WAITING_APPROVAL。Harness 不终结 Task，也不阻塞等待用户；返回持久化
            // 快照后由 Scheduler 释放 Lease 和本地执行槽位。
            if (cancellationSignal.isCancellationRequested()) {
                return abort(task.id(), cancellationReason(cancellationSignal));
            }
            AgentTask waiting = requireTask(task.id());
            if (waiting.status() != TaskStatus.WAITING_APPROVAL) {
                throw new IllegalStateException("Approval request did not suspend task");
            }
            LOGGER.info(
                    "infinity.agent.approval.waiting",
                    waiting.threadId(),
                    waiting.turnId(),
                    waiting.id(),
                    "approvalRequestId=" + pendingApproval.request().id()
            );
            return currentResult(waiting, "", "APPROVAL_REQUIRED");
        } catch (ModelResponseTerminatedException terminated) {
            // 模型已经返回非正常终态时，取消请求仍具有更高优先级；否则由 Harness
            // 一次提交安全输出、FAILED Step 与 Task/Turn/Thread，消除恢复重采样窗口。
            if (cancellationSignal.isCancellationRequested()) {
                return abort(task.id(), cancellationReason(cancellationSignal));
            }
            return failModelResponse(task.id(), terminated);
        } catch (ReconciliationRequiredException reconciliation) {
            // 如果同时发生用户中断，显式中断优先于对账状态；否则必须阻断自动恢复，
            // 由人工确认非幂等工具是否已经产生外部副作用。
            if (cancellationSignal.isCancellationRequested()) {
                return abort(task.id(), cancellationReason(cancellationSignal));
            }
            return reconciliationRequired(task.id(), reconciliation.getMessage());
        } catch (RuntimeException failure) {
            // 异常路径同样在写 FAILED 前重新检查取消信号，保持中断语义的优先级。
            if (cancellationSignal.isCancellationRequested()) {
                return abort(task.id(), cancellationReason(cancellationSignal));
            }
            LOGGER.error(
                    "infinity.agent.task.failed",
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    failure
            );
            return fail(task.id(), failure);
        }
    }

    /**
     * 在协作式取消宽限期结束后强制关闭任务。
     *
     * <p>该调用只负责持久化终态收口；具体执行线程的中断由调度器负责。</p>
     *
     * @param taskId 待终止任务标识
     * @param reason 强制终止原因
     * @return 数据库中最终生效的任务结果
     */
    public RunTurnResult forceAbort(UUID taskId, TaskAbortReason reason) {
        Objects.requireNonNull(reason, "reason must not be null");
        return abort(taskId, reason);
    }

    /**
     * 原子获取任务启动权，并同步推进 Turn、Thread 与事件日志。
     *
     * <p>Task 状态是启动权的唯一判据；只有成功把可启动状态 CAS 为 RUNNING 的
     * 调用方，才允许继续写入 Turn 和 Thread 的运行状态。</p>
     */
    private boolean transitionToRunning(
            AgentTask task,
            AgentTurn turn,
            AgentThread thread,
            Instant now
    ) {
        boolean transitioned = stateStore.startTaskAttempt(
                task.id(),
                task.attempt(),
                STARTABLE,
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.TASK_STARTED,
                        EventPayloads.task(task.id(), TaskStatus.RUNNING.name(), task.attempt()), now
                ),
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.TURN_STARTED,
                        EventPayloads.turnStarted(task.id(), task.attempt() > 1), now
                ),
                now
        );
        if (!transitioned) {
            return false;
        }
        LOGGER.info(
                "infinity.agent.task.started",
                thread.id(),
                turn.id(),
                task.id(),
                "kind=" + task.kind().name() + " attempt=" + task.attempt()
        );
        return true;
    }

    /**
     * 尝试把运行中的任务终结为成功。
     *
     * <p>进程内锁减少同一 JVM 的竞争，持久化 CAS 才是跨 JVM 的最终裁决。</p>
     */
    private RunTurnResult complete(UUID taskId, SessionTaskResult result) {
        synchronized (finalizationLock(taskId)) {
            AgentTask task = requireTask(taskId);
            // 中断请求一旦已经持久化，就不能被稍后到达的成功结果覆盖。
            if (task.status() == TaskStatus.INTERRUPTING) {
                return abortInsideLock(task, TaskAbortReason.USER_INTERRUPTED);
            }
            if (task.status().isTerminal()) {
                return currentResult(task, result.finalText(), "");
            }
            Instant now = clock.instant();
            AgentStep finalStep = stateStore.findStep(result.finalStepId()).orElse(null);
            if (finalStep == null || !finalStep.taskId().equals(task.id())) {
                throw new IllegalStateException("最终响应对应的 FINAL_READY Step 不存在");
            }
            TaskFinalizationOutcome outcome = stateStore.finalizeFinalResponse(
                    new FinalResponseFinalization(
                            task.id(),
                            task.attempt(),
                            finalStep.id(),
                            new ItemWrite(
                                    UUID.randomUUID(), AgentItemType.STEP_COMPLETED,
                                    EventPayloads.step(
                                            finalStep.sequence(),
                                            finalStep.taskAttempt(),
                                            finalStep.snapshotFingerprint()
                                    ),
                                    now
                            ),
                            new ItemWrite(
                                    UUID.randomUUID(), AgentItemType.TURN_COMPLETED,
                                    EventPayloads.text(
                                            "status", TurnStatus.COMPLETED.name()
                                    ),
                                    now
                            ),
                            now
                    )
            );
            if (outcome == TaskFinalizationOutcome.INPUT_PENDING) {
                LOGGER.info(
                        "infinity.agent.final_response.input_pending",
                        task.threadId(),
                        task.turnId(),
                        task.id(),
                        "step=" + finalStep.sequence() + " attempt=" + task.attempt()
                );
                return null;
            }
            if (outcome != TaskFinalizationOutcome.FINALIZED) {
                LOGGER.warn(
                        "infinity.agent.final_response.lost_race",
                        task.threadId(),
                        task.turnId(),
                        task.id(),
                        "step=" + finalStep.sequence() + " attempt=" + task.attempt()
                );
                return currentResult(requireTask(taskId), result.finalText(), "");
            }
            LOGGER.info(
                    "infinity.agent.task.completed",
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    "steps=" + requireTask(taskId).lastCompletedStep()
            );
            return new RunTurnResult(
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    ThreadStatus.IDLE,
                    TurnStatus.COMPLETED,
                    TaskStatus.COMPLETED,
                    false,
                    result.finalText(),
                    ""
            );
        }
    }

    /**
     * 获取任务级终结锁并执行中断终态收口。
     *
     * @param taskId 待中断任务标识
     * @param reason 中断原因
     * @return 数据库中最终生效的任务结果
     */
    private RunTurnResult abort(UUID taskId, TaskAbortReason reason) {
        synchronized (finalizationLock(taskId)) {
            return abortInsideLock(requireTask(taskId), reason);
        }
    }

    /**
     * 在持有任务终结锁时关闭开放工具账本并写入 ABORTED 终态。
     *
     * <p>该方法先通过统一 Store 命令原子提交 INTERRUPTING 与取消请求 Item，再使用
     * 持久化 CAS 收口终态。本地锁只减少当前进程内重复执行收尾逻辑的概率，不能替代
     * task attempt fencing 或数据库原子更新。</p>
     *
     * @param task 当前持久化任务
     * @param reason 中断原因
     * @return 数据库中最终生效的任务结果
     */
    private RunTurnResult abortInsideLock(AgentTask task, TaskAbortReason reason) {
        if (task.status().isTerminal()) {
            return currentResult(task, "", task.status() == TaskStatus.ABORTED
                    ? "TURN_INTERRUPTED"
                    : task.status().name());
        }
        Instant now = clock.instant();
        TaskInterruptionOutcome interruption = stateStore.requestTaskInterruption(
                new TaskInterruptionRequest(
                        task.id(),
                        task.attempt(),
                        new ItemWrite(
                                UUID.randomUUID(),
                                AgentItemType.TASK_CANCELLATION_REQUESTED,
                                EventPayloads.cancellationRequested(reason, "HARNESS_FINALIZATION"),
                                now
                        )
                )
        );
        if (interruption == TaskInterruptionOutcome.LOST_RACE) {
            return currentResult(requireTask(task.id()), "", "TURN_INTERRUPTED");
        }

        // 在任务进入终态前关闭派发边界两侧的工具账本。
        // 尚未派发的调用可以安全标记为 ABORTED；已经派发的调用只能标记为 UNKNOWN，
        // 因为仅凭线程中断无法推断真实外部副作用是否已经发生。
        ToolAbortSummary toolAbortSummary = stateStore.closeOpenToolExecutionsForAbort(
                task.id(),
                now
        );

        // 中断标记、Task/Turn/Thread 终态和中断 Item 在同一事务中提交。
        // CONTEXT 对应 Codex 的环境上下文片段，不把 Runtime 事实提升为开发者指令。
        TaskFinalizationOutcome outcome = stateStore.finalizeTask(new TaskFinalization(
                task.id(), task.attempt(), Set.of(TaskStatus.INTERRUPTING),
                TaskStatus.ABORTED, TurnStatus.ABORTED, ThreadStatus.IDLE,
                new TranscriptWrite(
                        UUID.randomUUID(), TranscriptEntryType.CONTEXT, null, null, null,
                        INTERRUPTION_MARKER, now
                ),
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.TURN_INTERRUPTED,
                        EventPayloads.interruption(reason, INTERRUPTION_MARKER), now
                ),
                false,
                now
        ));
        if (outcome != TaskFinalizationOutcome.FINALIZED) {
            return currentResult(requireTask(task.id()), "", "TURN_INTERRUPTED");
        }
        LOGGER.warn(
                "infinity.agent.task.interrupted",
                task.threadId(),
                task.turnId(),
                task.id(),
                "reason=" + reason.name()
                        + " abortedBeforeDispatch=" + toolAbortSummary.abortedBeforeDispatch()
                        + " unknownAfterDispatch=" + toolAbortSummary.unknownAfterDispatch()
        );
        return new RunTurnResult(
                task.threadId(),
                task.turnId(),
                task.id(),
                ThreadStatus.IDLE,
                TurnStatus.ABORTED,
                TaskStatus.ABORTED,
                true,
                "",
                "TURN_INTERRUPTED"
        );
    }

    /**
     * 把无法自动判断外部副作用的任务终结为人工对账状态。
     */
    private RunTurnResult reconciliationRequired(UUID taskId, String message) {
        synchronized (finalizationLock(taskId)) {
            AgentTask task = requireTask(taskId);
            if (task.status().isTerminal()) {
                return currentResult(task, "", "RECONCILIATION_REQUIRED");
            }
            Instant now = clock.instant();
            ToolAbortSummary toolAbortSummary = stateStore.closeOpenToolExecutionsForAbort(
                    task.id(),
                    now
            );
            TaskFinalizationOutcome outcome = stateStore.finalizeTask(new TaskFinalization(
                    task.id(), task.attempt(), Set.of(TaskStatus.RUNNING),
                    TaskStatus.RECONCILIATION_REQUIRED,
                    TurnStatus.RECONCILIATION_REQUIRED,
                    ThreadStatus.FAILED,
                    null,
                    new ItemWrite(
                            UUID.randomUUID(), AgentItemType.RECOVERY_BLOCKED,
                            EventPayloads.error("RECONCILIATION_REQUIRED", safe(message)), now
                    ),
                    false,
                    now
            ));
            if (outcome != TaskFinalizationOutcome.FINALIZED) {
                return currentResult(requireTask(taskId), "", "RECONCILIATION_REQUIRED");
            }
            LOGGER.warn(
                    "infinity.agent.task.reconciliation_required",
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    "abortedBeforeDispatch=" + toolAbortSummary.abortedBeforeDispatch()
                            + " unknownAfterDispatch=" + toolAbortSummary.unknownAfterDispatch()
            );
            return new RunTurnResult(
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    ThreadStatus.FAILED,
                    TurnStatus.RECONCILIATION_REQUIRED,
                    TaskStatus.RECONCILIATION_REQUIRED,
                    false,
                    "",
                    "RECONCILIATION_REQUIRED"
            );
        }
    }

    /**
     * 关闭仍开放的工具账本，并把任务终结为失败。
     */
    private RunTurnResult fail(UUID taskId, RuntimeException failure) {
        String errorCode = runtimeErrorCode(failure);
        synchronized (finalizationLock(taskId)) {
            AgentTask task = requireTask(taskId);
            if (task.status().isTerminal()) {
                return currentResult(task, "", errorCode);
            }
            Instant now = clock.instant();
            ToolAbortSummary toolAbortSummary = stateStore.closeOpenToolExecutionsForAbort(
                    task.id(),
                    now
            );
            TaskFinalizationOutcome outcome = stateStore.finalizeTask(new TaskFinalization(
                    task.id(), task.attempt(), Set.of(TaskStatus.RUNNING),
                    TaskStatus.FAILED, TurnStatus.FAILED, ThreadStatus.FAILED,
                    null,
                    new ItemWrite(
                            UUID.randomUUID(), AgentItemType.ERROR,
                            EventPayloads.error(errorCode, runtimeErrorMessage(failure)), now
                    ),
                    false,
                    now
            ));
            if (outcome != TaskFinalizationOutcome.FINALIZED) {
                return currentResult(requireTask(taskId), "", errorCode);
            }
            LOGGER.warn(
                    "infinity.agent.task.open_tools_closed_on_failure",
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    "abortedBeforeDispatch=" + toolAbortSummary.abortedBeforeDispatch()
                            + " unknownAfterDispatch=" + toolAbortSummary.unknownAfterDispatch()
            );
            RunTurnResult result = new RunTurnResult(
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    ThreadStatus.FAILED,
                    TurnStatus.FAILED,
                    TaskStatus.FAILED,
                    false,
                    "",
                    errorCode
            );
            notifyTurnError(task, result, turnErrorKind(failure));
            return result;
        }
    }

    /**
     * 原子保存非正常模型响应的安全完成项，并终结任务聚合。
     *
     * <p>该路径不调用普通 {@link #fail(UUID, RuntimeException)}，因为后者只收口任务，
     * 无法保证模型输出与 FAILED Step 在相同事务中提交。</p>
     */
    private RunTurnResult failModelResponse(
            UUID taskId,
            ModelResponseTerminatedException terminated
    ) {
        synchronized (finalizationLock(taskId)) {
            AgentTask task = requireTask(taskId);
            if (task.status() == TaskStatus.INTERRUPTING) {
                return abortInsideLock(task, TaskAbortReason.USER_INTERRUPTED);
            }
            if (task.status().isTerminal()) {
                return currentResult(task, "", terminated.errorCode());
            }
            TaskFinalizationOutcome outcome = stateStore.finalizeModelResponseFailure(
                    new ModelResponseFailureFinalization(
                            task.id(),
                            task.attempt(),
                            terminated.stepId(),
                            dev.infinityagent.domain.task.StepStatus.MODEL_RUNNING,
                            terminated.transcripts(),
                            terminated.items(),
                            new ItemWrite(
                                    UUID.randomUUID(),
                                    AgentItemType.ERROR,
                                    EventPayloads.error(
                                            terminated.errorCode(),
                                            terminated.safeMessage()
                                    ),
                                    terminated.terminatedAt()
                            ),
                            terminated.terminatedAt()
                    )
            );
            if (outcome != TaskFinalizationOutcome.FINALIZED) {
                AgentTask latest = requireTask(taskId);
                if (latest.status() == TaskStatus.INTERRUPTING) {
                    return abortInsideLock(latest, TaskAbortReason.USER_INTERRUPTED);
                }
                return currentResult(latest, "", terminated.errorCode());
            }
            LOGGER.warn(
                    "infinity.agent.model.response_failure_finalized",
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    "stepId=" + terminated.stepId()
                            + " errorCode=" + terminated.errorCode()
                            + " transcriptItems=" + terminated.transcripts().size()
                            + " observationItems=" + terminated.items().size()
            );
            RunTurnResult result = new RunTurnResult(
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    ThreadStatus.FAILED,
                    TurnStatus.FAILED,
                    TaskStatus.FAILED,
                    false,
                    "",
                    terminated.errorCode()
            );
            notifyTurnError(task, result, TurnErrorKind.TURN_ERROR);
            return result;
        }
    }

    /**
     * 在任务错误事实提交后隔离调用 Turn 生命周期扩展。
     *
     * <p>扩展失败不能回滚或覆盖已经持久化的 Task/Turn 终态；它只会产生安全日志，后续由
     * 扩展自身的持久化恢复语义处理。</p>
     */
    private void notifyTurnError(
            AgentTask task,
            RunTurnResult result,
            TurnErrorKind errorKind
    ) {
        try {
            turnErrorListener.onTurnError(task, result, errorKind);
        } catch (RuntimeException listenerFailure) {
            LOGGER.warn(
                    "infinity.agent.turn.error_listener_failed",
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    "errorKind=" + errorKind.name()
                            + " errorType=" + listenerFailure.getClass().getSimpleName()
            );
        }
    }

    /** 根据稳定模型错误分类区分硬额度与普通终止性 Turn 错误。 */
    private static TurnErrorKind turnErrorKind(RuntimeException failure) {
        if (failure instanceof ModelException modelFailure
                && modelFailure.kind() == dev.infinityagent.model.exception.ModelErrorKind.USAGE_LIMIT_EXCEEDED) {
            return TurnErrorKind.USAGE_LIMIT_EXCEEDED;
        }
        return TurnErrorKind.TURN_ERROR;
    }

    /**
     * 将内部异常映射为稳定错误码，避免控制面依赖具体异常类名。
     *
     * @param failure Runtime 异常
     * @return 稳定错误码
     */
    private static String runtimeErrorCode(RuntimeException failure) {
        if (failure instanceof ModelConfigurationDriftException) {
            return "MODEL_CONFIGURATION_DRIFT";
        }
        if (failure instanceof ModelResponseTerminatedException terminated) {
            return terminated.errorCode();
        }
        if (failure instanceof ModelException modelFailure) {
            return "MODEL_" + modelFailure.kind().name();
        }
        if (failure instanceof FatalToolExecutionException) {
            return "FATAL_TOOL_ERROR";
        }
        if (failure instanceof MaximumStepsExceededException) {
            return "MAX_STEPS_EXCEEDED";
        }
        return "AGENT_RUNTIME_FAILURE";
    }

    /**
     * 生成稳定且可安全返回给客户端的错误说明，不持久化供应商响应正文或工具数据。
     */
    private static String runtimeErrorMessage(RuntimeException failure) {
        if (failure instanceof ModelConfigurationDriftException drift) {
            return "Model configuration drift: " + drift.driftKind().name();
        }
        if (failure instanceof ModelResponseTerminatedException terminated) {
            return terminated.safeMessage();
        }
        if (failure instanceof ModelException modelFailure) {
            return "Model invocation failed: " + modelFailure.kind().name();
        }
        if (failure instanceof FatalToolExecutionException) {
            return "Tool execution failed";
        }
        if (failure instanceof MaximumStepsExceededException) {
            return "Agent exceeded the configured step budget";
        }
        return "Unexpected agent runtime failure";
    }

    /**
     * 从最新持久化聚合状态构造返回结果。
     *
     * <p>当终态 CAS 失败时说明其他线程或节点已经抢先完成状态迁移，调用方必须读取
     * 当前数据库状态，而不是使用本地预期状态覆盖赢家。</p>
     *
     * @param task 最新任务状态
     * @param finalText 可选最终文本
     * @param errorCode 可选错误码
     * @return 与持久化状态一致的结果
     */
    private RunTurnResult currentResult(AgentTask task, String finalText, String errorCode) {
        AgentThread thread = requireThread(task.threadId());
        AgentTurn turn = requireTurn(task.turnId());
        return new RunTurnResult(
                task.threadId(),
                task.turnId(),
                task.id(),
                thread.status(),
                turn.status(),
                task.status(),
                task.status() == TaskStatus.ABORTED,
                finalText,
                errorCode
        );
    }

    /**
     * 获取当前 JVM 内用于串行化同一任务收尾逻辑的锁对象。
     *
     * @param taskId 任务标识
     * @return 任务级锁对象
     */
    private Object finalizationLock(UUID taskId) {
        return finalizationLocks.computeIfAbsent(taskId, ignored -> new Object());
    }

    /**
     * 从取消信号中提取稳定中断原因；普通信号默认视为用户中断。
     *
     * @param signal 取消信号
     * @return 中断原因
     */
    private static TaskAbortReason cancellationReason(CancellationSignal signal) {
        return signal instanceof CancellationTokenSource source
                ? source.reason().orElse(TaskAbortReason.USER_INTERRUPTED)
                : TaskAbortReason.USER_INTERRUPTED;
    }

    /**
     * 读取任务，不存在时以 Runtime 不变量错误终止。
     *
     * @param id 任务标识
     * @return 持久化任务
     */
    private AgentTask requireTask(UUID id) {
        return stateStore.findTask(id)
                .orElseThrow(() -> new IllegalStateException("Missing task: " + id));
    }

    /**
     * 读取轮次，不存在时以 Runtime 不变量错误终止。
     *
     * @param id 轮次标识
     * @return 持久化轮次
     */
    private AgentTurn requireTurn(UUID id) {
        return stateStore.findTurn(id)
                .orElseThrow(() -> new IllegalStateException("Missing turn: " + id));
    }

    /**
     * 读取会话，不存在时以 Runtime 不变量错误终止。
     *
     * @param id 会话标识
     * @return 持久化会话
     */
    private AgentThread requireThread(UUID id) {
        return stateStore.findThread(id)
                .orElseThrow(() -> new IllegalStateException("Missing thread: " + id));
    }

    /**
     * 为可空错误消息提供稳定回退值。
     *
     * @param message 原始错误说明
     * @return 非空错误说明
     */
    private static String safe(String message) {
        return message == null || message.isBlank() ? "Runtime failure" : message;
    }
}
