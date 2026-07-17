package dev.infinityagent.runtime.harness;

import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.api.RunTurnResult;
import dev.infinityagent.runtime.cancellation.CancellationTokenSource;
import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.cancellation.ToolAbortSummary;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.exception.FatalToolExecutionException;
import dev.infinityagent.runtime.exception.MaximumStepsExceededException;
import dev.infinityagent.runtime.exception.ReconciliationRequiredException;
import dev.infinityagent.runtime.model.ModelInvocationRuntime;
import dev.infinityagent.runtime.step.StepContextFactory;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.tool.ToolCallRuntime;
import dev.infinityagent.domain.transcript.AgentItemType;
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
            "上一次执行已被中断。请重新检查仓库状态；除非存在明确的工具结果，"
                    + "否则不要假设中断时仍在执行的命令已经完成。";
    private static final Set<TaskStatus> STARTABLE = Set.of(
            TaskStatus.CREATED,
            TaskStatus.QUEUED,
            TaskStatus.RECOVERING
    );
    private static final Set<TaskStatus> INTERRUPTIBLE = Set.of(
            TaskStatus.CREATED,
            TaskStatus.QUEUED,
            TaskStatus.RUNNING,
            TaskStatus.RECOVERING
    );

    private final AgentStateStore stateStore;
    private final StepContextFactory stepContextFactory;
    private final ModelInvocationRuntime modelRuntime;
    private final ToolCallRuntime toolRuntime;
    private final Clock clock;
    private final Map<TaskKind, SessionTask> taskImplementations;
    private final Map<UUID, Object> finalizationLocks = new ConcurrentHashMap<>();
    /**
     * 创建统一任务生命周期外壳，并按任务类型建立不可变实现映射。
     *
     * @param stateStore 持久化状态端口
     * @param stepContextFactory 步骤快照工厂
     * @param modelRuntime 模型调用运行时
     * @param toolRuntime 工具调用运行时
     * @param clock 统一时钟
     * @param tasks 已注册的 SessionTask 实现
     */
    public AgentHarness(
            AgentStateStore stateStore,
            StepContextFactory stepContextFactory,
            ModelInvocationRuntime modelRuntime,
            ToolCallRuntime toolRuntime,
            Clock clock,
            List<? extends SessionTask> tasks
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.stepContextFactory = Objects.requireNonNull(
                stepContextFactory,
                "stepContextFactory must not be null"
        );
        this.modelRuntime = Objects.requireNonNull(modelRuntime, "modelRuntime must not be null");
        this.toolRuntime = Objects.requireNonNull(toolRuntime, "toolRuntime must not be null");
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
                modelRuntime,
                toolRuntime,
                clock
        );
        try {
            SessionTaskResult result = implementation.run(context, cancellationSignal);
            // SessionTask 可能刚返回时才收到取消信号。终结前再次检查可以避免
            // “用户已中断，但任务仍写成成功”的完成/中断竞态。
            if (cancellationSignal.isCancellationRequested()) {
                TaskAbortReason reason = cancellationReason(cancellationSignal);
                implementation.abort(context, reason);
                return abort(task.id(), reason);
            }
            return complete(task.id(), result.finalText());
        } catch (CancellationRequestedException cancelled) {
            TaskAbortReason reason = cancellationReason(cancellationSignal);
            implementation.abort(context, reason);
            return abort(task.id(), reason);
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
        boolean transitioned = stateStore.compareAndSetTaskStatus(
                task.id(),
                STARTABLE,
                TaskStatus.RUNNING,
                now
        );
        if (!transitioned) {
            return false;
        }
        // Task CAS 成功后再推进上层聚合状态，避免没有执行权的节点写入运行事件。
        stateStore.updateTurnStatus(turn.id(), TurnStatus.RUNNING, now);
        stateStore.updateThreadStatus(thread.id(), ThreadStatus.RUNNING, now);
        stateStore.appendItem(
                UUID.randomUUID(),
                thread.id(),
                turn.id(),
                task.id(),
                null,
                AgentItemType.TASK_STARTED,
                EventPayloads.task(task.id(), TaskStatus.RUNNING.name(), task.attempt()),
                now
        );
        stateStore.appendItem(
                UUID.randomUUID(),
                thread.id(),
                turn.id(),
                task.id(),
                null,
                AgentItemType.TURN_STARTED,
                EventPayloads.turnStarted(task.id(), task.attempt() > 1),
                now
        );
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
    private RunTurnResult complete(UUID taskId, String finalText) {
        synchronized (finalizationLock(taskId)) {
            AgentTask task = requireTask(taskId);
            // 中断请求一旦已经持久化，就不能被稍后到达的成功结果覆盖。
            if (task.status() == TaskStatus.INTERRUPTING) {
                return abortInsideLock(task, TaskAbortReason.USER_INTERRUPTED);
            }
            if (task.status().isTerminal()) {
                return currentResult(task, finalText, "");
            }
            Instant now = clock.instant();
            boolean won = stateStore.compareAndSetTaskStatus(
                    taskId,
                    Set.of(TaskStatus.RUNNING),
                    TaskStatus.COMPLETED,
                    now
            );
            if (!won) {
                return currentResult(requireTask(taskId), finalText, "");
            }
            stateStore.updateTurnStatus(task.turnId(), TurnStatus.COMPLETED, now);
            stateStore.updateThreadStatus(task.threadId(), ThreadStatus.IDLE, now);
            stateStore.appendItem(
                    UUID.randomUUID(),
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    null,
                    AgentItemType.TURN_COMPLETED,
                    EventPayloads.text("status", TurnStatus.COMPLETED.name()),
                    now
            );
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
                    finalText,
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
     * <p>该方法仍使用持久化 CAS 作为跨 JVM 的最终裁决，本地锁只减少当前进程内
     * 重复执行收尾逻辑的概率，不能替代数据库原子更新。</p>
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
        if (task.status() != TaskStatus.INTERRUPTING) {
            boolean interrupting = stateStore.compareAndSetTaskStatus(
                    task.id(),
                    INTERRUPTIBLE,
                    TaskStatus.INTERRUPTING,
                    now
            );
            if (!interrupting) {
                return currentResult(requireTask(task.id()), "", "TURN_INTERRUPTED");
            }
        }

        // 在任务进入终态前关闭派发边界两侧的工具账本。
        // 尚未派发的调用可以安全标记为 ABORTED；已经派发的调用只能标记为 UNKNOWN，
        // 因为仅凭线程中断无法推断真实外部副作用是否已经发生。
        ToolAbortSummary toolAbortSummary = stateStore.closeOpenToolExecutionsForAbort(
                task.id(),
                now
        );

        // 中断标记必须先于终态事件持久化，并且对模型可见。
        // 后续轮次不能因为进程已经重启，就推断先前执行中的命令已经成功完成。
        stateStore.appendTranscript(
                UUID.randomUUID(),
                task.threadId(),
                task.turnId(),
                task.id(),
                null,
                TranscriptEntryType.DEVELOPER,
                null,
                null,
                null,
                INTERRUPTION_MARKER,
                now
        );
        boolean finalized = stateStore.compareAndSetTaskStatus(
                task.id(),
                Set.of(TaskStatus.INTERRUPTING),
                TaskStatus.ABORTED,
                now
        );
        if (!finalized) {
            return currentResult(requireTask(task.id()), "", "TURN_INTERRUPTED");
        }
        stateStore.updateTurnStatus(task.turnId(), TurnStatus.ABORTED, now);
        stateStore.updateThreadStatus(task.threadId(), ThreadStatus.IDLE, now);
        stateStore.appendItem(
                UUID.randomUUID(),
                task.threadId(),
                task.turnId(),
                task.id(),
                null,
                AgentItemType.TURN_INTERRUPTED,
                EventPayloads.interruption(reason, INTERRUPTION_MARKER),
                now
        );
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
            boolean won = stateStore.compareAndSetTaskStatus(
                    task.id(),
                    Set.of(TaskStatus.RUNNING),
                    TaskStatus.RECONCILIATION_REQUIRED,
                    now
            );
            if (!won) {
                return currentResult(requireTask(taskId), "", "RECONCILIATION_REQUIRED");
            }
            stateStore.updateTurnStatus(task.turnId(), TurnStatus.RECONCILIATION_REQUIRED, now);
            stateStore.updateThreadStatus(task.threadId(), ThreadStatus.FAILED, now);
            stateStore.appendItem(
                    UUID.randomUUID(),
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    null,
                    AgentItemType.RECOVERY_BLOCKED,
                    EventPayloads.error("RECONCILIATION_REQUIRED", safe(message)),
                    now
            );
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
            boolean won = stateStore.compareAndSetTaskStatus(
                    task.id(),
                    Set.of(TaskStatus.RUNNING),
                    TaskStatus.FAILED,
                    now
            );
            if (!won) {
                return currentResult(requireTask(taskId), "", errorCode);
            }
            stateStore.updateTurnStatus(task.turnId(), TurnStatus.FAILED, now);
            stateStore.updateThreadStatus(task.threadId(), ThreadStatus.FAILED, now);
            stateStore.appendItem(
                    UUID.randomUUID(),
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    null,
                    AgentItemType.ERROR,
                    EventPayloads.error(errorCode, runtimeErrorMessage(failure)),
                    now
            );
            LOGGER.warn(
                    "infinity.agent.task.open_tools_closed_on_failure",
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
                    TurnStatus.FAILED,
                    TaskStatus.FAILED,
                    false,
                    "",
                    errorCode
            );
        }
    }

    /**
     * 将内部异常映射为稳定错误码，避免控制面依赖具体异常类名。
     *
     * @param failure Runtime 异常
     * @return 稳定错误码
     */
    private static String runtimeErrorCode(RuntimeException failure) {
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
