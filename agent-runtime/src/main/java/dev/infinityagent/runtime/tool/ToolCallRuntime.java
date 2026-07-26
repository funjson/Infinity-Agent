package dev.infinityagent.runtime.tool;

import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.cancellation.ToolAbortSummary;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.exception.FatalToolExecutionException;
import dev.infinityagent.runtime.exception.ReconciliationRequiredException;
import dev.infinityagent.runtime.step.StepContextSnapshot;
import dev.infinityagent.runtime.step.WorldStateProvider;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.support.Hashing;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.tool.ToolExecutionRecord;
import dev.infinityagent.domain.tool.ToolExecutionStatus;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.exception.ToolExecutionException;
import dev.infinityagent.tool.exception.ToolFailureKind;
import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.execution.ToolResult;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 实现工具参数校验、派发边界、并行栅栏、超时、取消和持久化终态。
 */
public final class ToolCallRuntime {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(ToolCallRuntime.class);
    private static final Duration RESULT_POLL_INTERVAL = Duration.ofMillis(50);

    private final AgentStateStore stateStore;
    private final WorldStateProvider worldStateProvider;
    private final ToolAuthorizationRuntime authorizationRuntime;
    private final ExecutorService executor;
    private final Clock clock;
    /**
     * 创建工具调用运行时，并校验状态存储、世界状态、执行器和时钟依赖。
     */
    public ToolCallRuntime(
            AgentStateStore stateStore,
            WorldStateProvider worldStateProvider,
            ToolAuthorizationRuntime authorizationRuntime,
            ExecutorService executor,
            Clock clock
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.worldStateProvider = Objects.requireNonNull(
                worldStateProvider,
                "worldStateProvider must not be null"
        );
        this.authorizationRuntime = Objects.requireNonNull(
                authorizationRuntime,
                "authorizationRuntime must not be null"
        );
        this.executor = Objects.requireNonNull(executor, "executor must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * 执行一次模型响应中声明的工具批次。
     *
     * <p>工具处理器可以根据定义并行运行，但结果收集严格按照模型原始调用顺序。
     * 每个调用在真正进入工具实现前都会跨过持久化派发边界，供中断和恢复判断
     * 外部副作用是否可能已经发生。</p>
     *
     * @param step 固定本次采样语义的步骤快照
     * @param calls 模型声明的工具调用
     * @param cancellationSignal 协作式取消信号
     * @return 按模型调用顺序排列的工具结果
     */
    public ToolBatchResult executeBatch(
            StepContextSnapshot step,
            List<ModelToolCallOutput> calls,
            CancellationSignal cancellationSignal
    ) {
        Objects.requireNonNull(step, "step must not be null");
        calls = List.copyOf(Objects.requireNonNull(calls, "calls must not be null"));
        Objects.requireNonNull(cancellationSignal, "cancellationSignal must not be null");
        validateUniqueCallIds(calls);

        // 每个采样步骤使用独立栅栏：PARALLEL_SAFE 共享读许可，EXCLUSIVE 获取写许可。
        // 这样只约束同批次工具，不会错误串行化其他 Thread 的独立工作。
        ToolExecutionGate gate = new ToolExecutionGate();
        AtomicReference<String> expectedWorkspaceRevision = new AtomicReference<>(
                step.worldState().workspaceRevision()
        );
        List<InvocationFuture> invocations = new ArrayList<>(calls.size());
        for (int index = 0; index < calls.size(); index++) {
            invocations.add(null);
        }
        List<PreparedInvocation> preparedInvocations = new ArrayList<>(calls.size());

        for (int index = 0; index < calls.size(); index++) {
            cancellationSignal.throwIfCancellationRequested();
            ModelToolCallOutput call = calls.get(index);
            AgentTool tool = step.toolCatalog().find(call.toolName()).orElse(null);
            if (tool == null) {
                invocations.set(index, completedFuture(ToolResult.modelVisibleFailure(
                        call.callId(),
                        "UNSUPPORTED_TOOL",
                        "Tool is not present in the step catalog: " + call.toolName()
                )));
                continue;
            }

            ToolDefinition definition = tool.definition();
            ToolExecutionRecord execution = prepareExecution(step, call, definition, index);
            ToolResult replay = terminalResult(execution, definition);
            if (replay != null) {
                invocations.set(index, completedFuture(replay));
                continue;
            }

            ToolContext authorizationContext = new ToolContext(
                    step.turn().threadId(),
                    step.turn().turnId(),
                    step.turn().taskId(),
                    step.stepId(),
                    step.fingerprint(),
                    step.worldState().workspaceRevision(),
                    execution.attempt(),
                    cancellationSignal
            );
            ToolResult denied = authorizationRuntime.authorize(
                    tool,
                    new ToolCall(call.callId(), call.toolName(), call.argumentsJson()),
                    authorizationContext,
                    step.taskAttempt()
            ).orElse(null);
            if (denied != null) {
                // Policy 拒绝发生在 PLANNED 派发边界之前，因此可以确定工具没有执行。
                // 将拒绝写为模型可见 FAILED 结果，后续恢复只会重放该事实。
                persistTerminal(
                        execution,
                        Set.of(ToolExecutionStatus.PLANNED),
                        denied,
                        ToolExecutionStatus.FAILED
                );
                invocations.set(index, completedFuture(resolvedResult(
                        execution.taskId(),
                        execution.callId(),
                        definition,
                        denied
                )));
                continue;
            }

            InvocationTiming timing = new InvocationTiming();
            preparedInvocations.add(new PreparedInvocation(
                    index,
                    call,
                    tool,
                    execution,
                    definition,
                    timing
            ));
        }

        // 整批授权全部完成后才提交任何 Future。若其中一个调用需要人工审批，
        // ApprovalRequiredException 会在这里之前退出，兄弟工具不会抢先产生副作用。
        for (PreparedInvocation prepared : preparedInvocations) {
            Future<ToolResult> future = executor.submit(() -> executeOne(
                    step,
                    prepared.call(),
                    prepared.tool(),
                    prepared.execution(),
                    gate,
                    expectedWorkspaceRevision,
                    prepared.timing(),
                    cancellationSignal,
                    step.turn().parallelToolCalls()
            ));
            invocations.set(prepared.index(), runningFuture(
                    future,
                    prepared.execution(),
                    prepared.definition(),
                    prepared.timing()
            ));
        }

        // Future 按调用顺序保存和等待，因此即使后面的并行工具更早完成，
        // 回传给模型的 Observation 顺序仍然稳定。
        List<ToolResult> orderedResults = new ArrayList<>(calls.size());
        for (InvocationFuture invocation : invocations) {
            try {
                ToolResult result = invocation.await(cancellationSignal);
                orderedResults.add(result);
                if (result.failureKind() == ToolFailureKind.CANCELLED) {
                    cancelOutstanding(step.turn().taskId(), invocations);
                    throw new CancellationRequestedException();
                }
                if (result.failureKind() == ToolFailureKind.FATAL) {
                    // FATAL 表示宿主已经无法安全继续当前采样步骤。
                    // 在向上抛出错误前必须关闭同批次的所有兄弟调用，避免 PLANNED 或 RUNNING
                    // 工具账本跨过 Turn 边界后成为不可解释的悬挂状态。
                    cancelOutstanding(step.turn().taskId(), invocations);
                    throw new FatalToolExecutionException(result.modelOutput());
                }
            } catch (ReconciliationRequiredException reconciliation) {
                cancelOutstanding(step.turn().taskId(), invocations);
                throw reconciliation;
            } catch (CancellationRequestedException cancelled) {
                cancelOutstanding(step.turn().taskId(), invocations);
                throw cancelled;
            } catch (FatalToolExecutionException fatal) {
                cancelOutstanding(step.turn().taskId(), invocations);
                throw fatal;
            } catch (RuntimeException unexpected) {
                cancelOutstanding(step.turn().taskId(), invocations);
                throw new FatalToolExecutionException("tool batch failed", unexpected);
            }
        }
        cancellationSignal.throwIfCancellationRequested();
        return new ToolBatchResult(orderedResults);
    }

    /**
     * 创建或恢复工具执行账本，并根据持久化状态决定重放策略。
     */
    private ToolExecutionRecord prepareExecution(
            StepContextSnapshot step,
            ModelToolCallOutput call,
            ToolDefinition definition,
            int callIndex
    ) {
        while (true) {
            ToolExecutionRecord existing = stateStore
                    .findToolExecution(step.turn().taskId(), call.callId())
                    .orElse(null);
            if (existing == null) {
                // PLANNED 是派发前的持久化边界。只有该记录写入成功后，执行器才允许
                // 提交工具实现，确保崩溃恢复能够区分“未派发”与“可能已执行”。
                Instant now = clock.instant();
                ToolExecutionRecord planned = new ToolExecutionRecord(
                        UUID.randomUUID(),
                        step.turn().threadId(),
                        step.turn().turnId(),
                        step.turn().taskId(),
                        step.taskAttempt(),
                        step.stepId(),
                        callIndex,
                        call.callId(),
                        call.toolName(),
                        call.argumentsJson(),
                        Hashing.sha256(call.argumentsJson()),
                        step.fingerprint(),
                        step.worldState().workspaceRevision(),
                        definition.idempotency().name(),
                        ToolExecutionStatus.PLANNED,
                        1,
                        null,
                        null,
                        null,
                        null,
                        null,
                        now,
                        now
                );
                return stateStore.insertToolExecution(planned);
            }

            validateReplayIdentity(existing, call, step);
            switch (existing.status()) {
                case SUCCEEDED, FAILED, ABORTED, PLANNED -> {
                    return existing;
                }
                case RUNNING -> throw new ReconciliationRequiredException(
                        "Tool execution is already marked running: " + call.callId()
                );
                case UNKNOWN -> {
                    // UNKNOWN 表示派发后失去执行结果。非幂等工具必须人工对账；
                    // 幂等工具可以通过 CAS 重新回到 PLANNED，并增加 attempt。
                    if (definition.idempotency() == ToolIdempotency.NON_IDEMPOTENT) {
                        throw new ReconciliationRequiredException(
                                "Unknown non-idempotent tool outcome: " + call.callId()
                        );
                    }
                    ToolExecutionRecord retry = copyExecution(
                            existing,
                            ToolExecutionStatus.PLANNED,
                            existing.attempt() + 1,
                            null,
                            null,
                            null,
                            null,
                            null,
                            clock.instant()
                    );
                    if (stateStore.compareAndSetToolExecution(
                            existing.taskId(),
                            existing.callId(),
                            Set.of(ToolExecutionStatus.UNKNOWN),
                            retry
                    )) {
                        return retry;
                    }
                    // 其他恢复 Worker 已经抢先完成状态迁移；重新读取持久化记录并按最新状态分类。
                }
            }
        }
    }

    /**
     * 执行单个工具调用，并以持久化 CAS 保护派发和终态边界。
     */
    private ToolResult executeOne(
            StepContextSnapshot step,
            ModelToolCallOutput call,
            AgentTool tool,
            ToolExecutionRecord execution,
            ToolExecutionGate gate,
            AtomicReference<String> expectedWorkspaceRevision,
            InvocationTiming timing,
            CancellationSignal cancellationSignal,
            boolean parallelToolCalls
    ) {
        ToolResult replay = terminalResult(execution, tool.definition());
        if (replay != null) {
            return replay;
        }

        ToolDefinition definition = tool.definition();
        ToolExecutionGate.Permit permit = gate.acquire(
                // Codex 只在模型和工具都允许并行时并发执行。供应商即使违反
                // parallel_tool_calls=false 返回多个调用，Harness 仍必须串行兜底。
                parallelToolCalls
                        ? definition.parallelism()
                        : ToolParallelism.EXCLUSIVE,
                cancellationSignal
        );
        try {
            timing.markExecutionStarted();
            cancellationSignal.throwIfCancellationRequested();

            // 写工具必须在派发前重新捕获 Workspace 版本。模型采样后若有外部修改，
            // 继续使用旧参数写入会造成任务漂移，因此返回 STALE_CONTEXT 要求重新采样。
            WorldStateSnapshot currentWorld = worldStateProvider.capture(step.turn());
            if (definition.mutatesWorldState()
                    && !currentWorld.workspaceRevision().equals(expectedWorkspaceRevision.get())) {
                ToolResult stale = ToolResult.staleContext(
                        call.callId(),
                        "Workspace changed after the model request; resample before writing"
                );
                persistTerminal(
                        execution,
                        Set.of(ToolExecutionStatus.PLANNED),
                        stale,
                        ToolExecutionStatus.FAILED
                );
                return resolvedResult(execution.taskId(), execution.callId(), definition, stale);
            }

            Instant startedAt = clock.instant();
            ToolExecutionRecord running = copyExecution(
                    execution,
                    ToolExecutionStatus.RUNNING,
                    execution.attempt(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    startedAt
            );
            // PLANNED -> RUNNING 是不可逆的派发边界。CAS 成功后即使本进程崩溃，
            // 恢复器也只能把无结果的调用视为 UNKNOWN，不能假设它没有执行。
            boolean dispatched = stateStore.compareAndSetToolExecution(
                    execution.taskId(),
                    execution.callId(),
                    Set.of(ToolExecutionStatus.PLANNED),
                    running
            );
            if (!dispatched) {
                return resolvedResult(
                        execution.taskId(),
                        execution.callId(),
                        definition,
                        null
                );
            }

            stateStore.appendItem(
                    UUID.randomUUID(),
                    step.turn().threadId(),
                    step.turn().turnId(),
                    step.turn().taskId(),
                    step.stepId(),
                    step.taskAttempt(),
                    AgentItemType.TOOL_STARTED,
                    EventPayloads.toolCall(
                            call.callId(),
                            call.toolName(),
                            running.argumentsHash(),
                            running.callIndex()
                    ),
                    startedAt
            );
            LOGGER.info(
                    "infinity.agent.tool.started",
                    AgentLogContext.task(
                            step.turn().threadId(),
                            step.turn().turnId(),
                            step.turn().taskId()
                    ).withStep(step.stepId()).withToolCall(call.callId()),
                    "step=" + step.stepNumber() + " tool=" + call.toolName()
            );

            ToolContext context = new ToolContext(
                    step.turn().threadId(),
                    step.turn().turnId(),
                    step.turn().taskId(),
                    step.stepId(),
                    step.fingerprint(),
                    currentWorld.workspaceRevision(),
                    running.attempt(),
                    cancellationSignal
            );
            ToolResult result;
            try {
                result = Objects.requireNonNull(
                        tool.execute(new ToolCall(
                                call.callId(),
                                call.toolName(),
                                call.argumentsJson()
                        ), context),
                        "tool returned null"
                );
            } catch (ToolExecutionException expected) {
                result = new ToolResult(
                        call.callId(),
                        false,
                        "",
                        expected.errorCode(),
                        safeMessage(expected.getMessage()),
                        expected.kind()
                );
            } catch (CancellationRequestedException cancelled) {
                // 此处已经跨过 RUNNING 派发边界。CancellationException 只表示本地
                // 观察到取消，不能证明外部副作用没有发生，因此必须先将裁决固化为
                // UNKNOWN。只有派发前取消或工具显式返回“已安全取消”时才使用 ABORTED。
                ToolExecutionRecord unknown = copyExecution(
                        running,
                        ToolExecutionStatus.UNKNOWN,
                        running.attempt(),
                        null,
                        null,
                        "TOOL_CANCELLED_AFTER_DISPATCH",
                        "Tool cancellation was observed after dispatch; side effect is unknown",
                        ToolFailureKind.CANCELLED.name(),
                        clock.instant()
                );
                stateStore.compareAndSetToolExecution(
                        running.taskId(),
                        running.callId(),
                        Set.of(ToolExecutionStatus.RUNNING),
                        unknown
                );
                throw cancelled;
            } catch (RuntimeException unexpected) {
                LOGGER.error(
                        "infinity.agent.tool.unexpected_failure",
                        step.turn().threadId(),
                        step.turn().turnId(),
                        step.turn().taskId(),
                        unexpected
                );
                if (definition.idempotency() == ToolIdempotency.NON_IDEMPOTENT) {
                    // 工具实现抛出未分类异常时，非幂等调用的真实副作用不可判断。
                    // 不能把它简单记为 FAILED 后重试，只能写 UNKNOWN 并阻断自动恢复。
                    ToolExecutionRecord unknown = copyExecution(
                            running,
                            ToolExecutionStatus.UNKNOWN,
                            running.attempt(),
                            null,
                            null,
                            "UNEXPECTED_TOOL_FAILURE",
                            "Tool failed after dispatch; side effect is unknown",
                            ToolFailureKind.FATAL.name(),
                            clock.instant()
                    );
                    boolean markedUnknown = stateStore.compareAndSetToolExecution(
                            running.taskId(),
                            running.callId(),
                            Set.of(ToolExecutionStatus.RUNNING),
                            unknown
                    );
                    if (markedUnknown) {
                        throw new ReconciliationRequiredException(
                                "Non-idempotent tool outcome is unknown: " + call.callId()
                        );
                    }
                    return resolvedResult(
                            running.taskId(),
                            running.callId(),
                            definition,
                            null
                    );
                }
                result = ToolResult.fatal(
                        call.callId(),
                        "UNEXPECTED_TOOL_FAILURE",
                        "Tool implementation failed"
                );
            }

            ToolExecutionStatus terminalStatus = result.success()
                    ? ToolExecutionStatus.SUCCEEDED
                    : result.failureKind() == ToolFailureKind.CANCELLED
                            ? ToolExecutionStatus.ABORTED
                            : ToolExecutionStatus.FAILED;
            // 终态写入要求当前状态仍为 RUNNING。若中断流程已经抢先改为 UNKNOWN，
            // 晚到的工具结果会 CAS 失败，随后按持久化状态解析，不能覆盖中断结论。
            boolean persisted = persistTerminal(
                    running,
                    Set.of(ToolExecutionStatus.RUNNING),
                    result,
                    terminalStatus
            );
            if (!persisted) {
                return resolvedResult(
                        running.taskId(),
                        running.callId(),
                        definition,
                        null
                );
            }
            if (result.success() && definition.mutatesWorldState()) {
                expectedWorkspaceRevision.set(
                        worldStateProvider.capture(step.turn()).workspaceRevision()
                );
            }
            return result;
        } finally {
            permit.close();
        }
    }

    /**
     * 只有当前调用方赢得终态 CAS 时，才持久化结果并发送对应 Item。
     */
    private boolean persistTerminal(
            ToolExecutionRecord execution,
            Set<ToolExecutionStatus> expected,
            ToolResult result,
            ToolExecutionStatus status
    ) {
        Instant now = clock.instant();
        ToolExecutionRecord terminal = copyExecution(
                execution,
                status,
                execution.attempt(),
                result.success(),
                result.output(),
                result.errorCode(),
                result.errorMessage(),
                result.failureKind() == null ? null : result.failureKind().name(),
                now
        );
        boolean persisted = stateStore.compareAndSetToolExecution(
                execution.taskId(),
                execution.callId(),
                expected,
                terminal
        );
        if (!persisted) {
            return false;
        }

        AgentItemType itemType = status == ToolExecutionStatus.ABORTED
                ? AgentItemType.TOOL_ABORTED
                : AgentItemType.TOOL_RESULT;
        stateStore.appendItem(
                UUID.randomUUID(),
                terminal.threadId(),
                terminal.turnId(),
                terminal.taskId(),
                terminal.stepId(),
                terminal.taskAttempt(),
                itemType,
                EventPayloads.toolResult(
                        terminal.callId(),
                        terminal.toolName(),
                        result.success(),
                        result.errorCode()
                ),
                now
        );
        LOGGER.info(
                "infinity.agent.tool.completed",
                AgentLogContext.task(
                        terminal.threadId(),
                        terminal.turnId(),
                        terminal.taskId()
                ).withStep(terminal.stepId()).withToolCall(terminal.callId()),
                "tool=" + terminal.toolName() + " status=" + status.name()
        );
        return true;
    }

    /**
     * 在终态迁移竞态失败后，把最新持久化状态转换为模型可见结果。
     *
     * <p>只有当前调用方已经成功持久化结果、但随后暂时无法重新读取时才使用
     * {@code fallback}；{@code UNKNOWN} 永远不能转换成成功观察结果。</p>
     */
    private ToolResult resolvedResult(
            UUID taskId,
            String callId,
            ToolDefinition definition,
            ToolResult fallback
    ) {
        ToolExecutionRecord durable = stateStore.findToolExecution(taskId, callId).orElse(null);
        if (durable == null) {
            if (fallback != null) {
                return fallback;
            }
            throw new ReconciliationRequiredException(
                    "Tool execution disappeared after dispatch: " + callId
            );
        }
        ToolResult result = terminalResult(durable, definition);
        if (result != null) {
            return result;
        }
        if (durable.status() == ToolExecutionStatus.UNKNOWN) {
            if (definition.idempotency() == ToolIdempotency.NON_IDEMPOTENT) {
                throw new ReconciliationRequiredException(
                        "Unknown non-idempotent tool outcome: " + callId
                );
            }
            throw new CancellationRequestedException();
        }
        throw new ReconciliationRequiredException(
                "Tool execution has unresolved durable status " + durable.status() + ": " + callId
        );
    }

    /**
     * 将工具账本终态转换为模型可见结果。
     *
     * <p>{@code UNKNOWN} 对非幂等工具直接触发人工对账；对幂等工具返回 {@code null}，
     * 允许上层恢复流程重新规划并安全重放。</p>
     *
     * @param execution 工具执行账本
     * @param definition 工具定义
     * @return 可直接回填的结果；仍需重放时返回 {@code null}
     */
    private static ToolResult terminalResult(
            ToolExecutionRecord execution,
            ToolDefinition definition
    ) {
        return switch (execution.status()) {
            case SUCCEEDED -> ToolResult.success(execution.callId(), value(execution.output()));
            case FAILED -> new ToolResult(
                    execution.callId(),
                    false,
                    "",
                    value(execution.errorCode()),
                    value(execution.errorMessage()),
                    parseFailureKind(execution.failureKind())
            );
            case ABORTED -> ToolResult.cancelled(
                    execution.callId(),
                    value(execution.errorMessage())
            );
            case UNKNOWN -> {
                if (definition.idempotency() == ToolIdempotency.NON_IDEMPOTENT) {
                    throw new ReconciliationRequiredException(
                            "Unknown non-idempotent tool outcome: " + execution.callId()
                    );
                }
                yield null;
            }
            case PLANNED, RUNNING -> null;
        };
    }

    /**
     * 取消本地 Future，并关闭任务中所有未进入终态的工具调用。
     *
     * <p>PLANNED 表示尚未开始派发，可以安全转为 ABORTED；RUNNING 表示执行器可能已经产生
     * 外部副作用，只能转为 UNKNOWN。晚到 Worker 的终态写入要求原状态仍为 RUNNING，
     * 因而不能覆盖中断流程已经写入的终态。</p>
     */
    private void cancelOutstanding(UUID taskId, List<InvocationFuture> invocations) {
        // 与 Codex 的“先裁决终态，再终止执行资源”原则一致：持久化账本必须先关闭，
        // 否则被中断的工具线程可能抢先把晚到成功写入 RUNNING 记录。
        ToolAbortSummary summary = stateStore.closeOpenToolExecutionsForAbort(
                taskId,
                clock.instant()
        );
        invocations.forEach(InvocationFuture::cancel);
        if (summary.abortedBeforeDispatch() > 0 || summary.unknownAfterDispatch() > 0) {
            LOGGER.warn(
                    "infinity.agent.tool.batch_cancelled",
                    null,
                    null,
                    taskId,
                    "abortedBeforeDispatch=" + summary.abortedBeforeDispatch()
                            + " unknownAfterDispatch=" + summary.unknownAfterDispatch()
            );
        }
    }

    /**
     * 基于现有工具账本创建状态迁移后的不可变副本。
     *
     * @param source 原始账本
     * @param status 新状态
     * @param attempt 新执行次数
     * @param success 可空成功标记
     * @param output 可空输出
     * @param errorCode 可空错误码
     * @param errorMessage 可空错误说明
     * @param failureKind 可空失败类型
     * @param now 更新时间
     * @return 新账本快照
     */
    private static ToolExecutionRecord copyExecution(
            ToolExecutionRecord source,
            ToolExecutionStatus status,
            int attempt,
            Boolean success,
            String output,
            String errorCode,
            String errorMessage,
            String failureKind,
            Instant now
    ) {
        return new ToolExecutionRecord(
                source.id(),
                source.threadId(),
                source.turnId(),
                source.taskId(),
                source.taskAttempt(),
                source.stepId(),
                source.callIndex(),
                source.callId(),
                source.toolName(),
                source.argumentsJson(),
                source.argumentsHash(),
                source.snapshotFingerprint(),
                source.workspaceRevision(),
                source.retryMode(),
                status,
                attempt,
                success,
                output,
                errorCode,
                errorMessage,
                failureKind,
                source.createdAt(),
                now
        );
    }

    /**
     * 解析持久化失败类型；旧记录缺失该字段时按模型可见错误处理。
     *
     * @param value 持久化枚举名称
     * @return 工具失败类型
     */
    private static ToolFailureKind parseFailureKind(String value) {
        if (value == null || value.isBlank()) {
            return ToolFailureKind.MODEL_VISIBLE;
        }
        return ToolFailureKind.valueOf(value);
    }

    /**
     * 校验恢复调用与原始工具调用具有完全相同的名称、参数和步骤语义。
     *
     * <p>Call ID 只能标识同一个逻辑调用；若被复用于不同参数或不同快照，自动重放
     * 可能重复错误副作用，因此必须进入人工对账。</p>
     *
     * @param existing 原始工具账本
     * @param call 当前模型调用
     * @param step 当前步骤快照
     */
    private static void validateReplayIdentity(
            ToolExecutionRecord existing,
            ModelToolCallOutput call,
            StepContextSnapshot step
    ) {
        if (!existing.toolName().equals(call.toolName())
                || !existing.argumentsHash().equals(Hashing.sha256(call.argumentsJson()))
                || !existing.snapshotFingerprint().equals(step.fingerprint())) {
            throw new ReconciliationRequiredException(
                    "Tool call id was reused with different step semantics: " + call.callId()
            );
        }
    }

    /**
     * 校验同一模型响应中的 Tool Call ID 不重复。
     *
     * @param calls 模型工具调用集合
     */
    private static void validateUniqueCallIds(List<ModelToolCallOutput> calls) {
        Set<String> ids = new HashSet<>();
        for (ModelToolCallOutput call : calls) {
            if (!ids.add(call.callId())) {
                throw new FatalToolExecutionException("Duplicate tool call id: " + call.callId());
            }
        }
    }

    /**
     * 为工具异常提供稳定且非空的模型可见说明。
     *
     * @param message 工具异常消息
     * @return 非空说明
     */
    private static String safeMessage(String message) {
        return message == null || message.isBlank() ? "Tool failed" : message;
    }

    /**
     * 将数据库中的可空文本转换为模型协议使用的非空文本。
     *
     * @param value 可空文本
     * @return 非空文本
     */
    private static String value(String value) {
        return value == null ? "" : value;
    }

    /**
     * 单独记录工具处理器真正获得执行许可的时刻，不把线程池排队时间计入处理器超时。
     */
    private static final class InvocationTiming {
        private static final long NOT_STARTED = Long.MIN_VALUE;
        private final AtomicLong executionStartedNanos = new AtomicLong(NOT_STARTED);

        /**
         * 在真正取得执行栅栏后记录处理器起始时间。
         */
        void markExecutionStarted() {
            executionStartedNanos.compareAndSet(NOT_STARTED, System.nanoTime());
        }

        /**
         * 计算工具处理器剩余超时预算。
         *
         * <p>尚未取得执行许可时返回无界值，确保排队等待排他栅栏不消耗处理器预算。</p>
         *
         * @param timeout 工具处理器超时
         * @return 剩余纳秒数
         */
        long remainingNanos(Duration timeout) {
            long started = executionStartedNanos.get();
            if (started == NOT_STARTED) {
                return Long.MAX_VALUE;
            }
            return timeout.toNanos() - (System.nanoTime() - started);
        }
    }

    /**
     * 保存完成动态授权、但尚未提交执行器的工具调用。
     *
     * <p>整批调用都形成该对象后才创建 Future，确保任一 ASK 决定都能在零派发状态下
     * 挂起整个 Task。</p>
     */
    private record PreparedInvocation(
            int index,
            ModelToolCallOutput call,
            AgentTool tool,
            ToolExecutionRecord execution,
            ToolDefinition definition,
            InvocationTiming timing
    ) {
    }

    /**
     * 关联单个工具 Future、持久化账本和超时计时状态。
     */
    private final class InvocationFuture {
        private final Future<ToolResult> future;
        private final ToolExecutionRecord execution;
        private final ToolDefinition definition;
        private final InvocationTiming timing;
        private final ToolResult completed;

        /**
         * 创建运行中或已完成的工具 Future 包装对象。
         *
         * @param future 运行中 Future；已完成结果场景可为空
         * @param execution 工具账本；已完成结果场景可为空
         * @param definition 工具定义；已完成结果场景可为空
         * @param timing 处理器计时状态；已完成结果场景可为空
         * @param completed 已完成结果；运行中场景为空
         */
        private InvocationFuture(
                Future<ToolResult> future,
                ToolExecutionRecord execution,
                ToolDefinition definition,
                InvocationTiming timing,
                ToolResult completed
        ) {
            this.future = future;
            this.execution = execution;
            this.definition = definition;
            this.timing = timing;
            this.completed = completed;
        }

        /**
         * 按短轮询间隔等待结果，同时持续响应取消和处理器超时。
         *
         * @param cancellationSignal 协作式取消信号
         * @return 工具结果
         */
        ToolResult await(CancellationSignal cancellationSignal) {
            if (completed != null) {
                return completed;
            }
            while (true) {
                cancellationSignal.throwIfCancellationRequested();
                if (future.isDone()) {
                    return joinCompletedFuture();
                }

                long remaining = timing.remainingNanos(definition.timeout());
                if (remaining <= 0L) {
                    return timeout();
                }
                long pollNanos = remaining == Long.MAX_VALUE
                        ? RESULT_POLL_INTERVAL.toNanos()
                        : Math.min(remaining, RESULT_POLL_INTERVAL.toNanos());
                try {
                    return future.get(Math.max(pollNanos, 1L), TimeUnit.NANOSECONDS);
                } catch (TimeoutException notYetComplete) {
                    // 轮询让协作式取消具有时间上界，同时保持工具结果按照模型原始调用顺序汇总。
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    cancellationSignal.throwIfCancellationRequested();
                    throw new FatalToolExecutionException(
                            "Interrupted while waiting for tool",
                            interrupted
                    );
                } catch (ExecutionException failed) {
                    throw unwrapFailure(failed);
                }
            }
        }

        /**
         * 返回当前调用对应的持久化账本。
         *
         * @return 工具账本
         */
        ToolExecutionRecord execution() {
            return execution;
        }

        /**
         * 请求中断本地 Future；持久化状态由批次取消流程统一关闭。
         */
        void cancel() {
            if (future != null) {
                future.cancel(true);
            }
        }

        /**
         * 收集已经完成的 Future，并保持 Runtime 异常语义。
         *
         * @return 工具结果
         */
        private ToolResult joinCompletedFuture() {
            try {
                return future.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new FatalToolExecutionException(
                        "Interrupted while collecting completed tool",
                        interrupted
                );
            } catch (ExecutionException failed) {
                throw unwrapFailure(failed);
            }
        }

        /**
         * 解包执行器异常，保留 Runtime 异常或转换为致命工具错误。
         *
         * @param failed Future 包装异常
         * @return Runtime 异常
         */
        private RuntimeException unwrapFailure(ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) {
                return runtime;
            }
            return new FatalToolExecutionException("Tool task failed", cause);
        }

        /**
         * 处理工具超时，并根据幂等性决定模型可见失败或人工对账。
         *
         * @return 幂等工具的超时结果
         */
        private ToolResult timeout() {
            ToolResult timedOut = ToolResult.modelVisibleFailure(
                    execution.callId(),
                    "TOOL_TIMEOUT",
                    "Tool exceeded its configured timeout"
            );
            if (definition.idempotency() == ToolIdempotency.NON_IDEMPOTENT) {
                ToolExecutionRecord unknown = copyExecution(
                        execution,
                        ToolExecutionStatus.UNKNOWN,
                        execution.attempt(),
                        null,
                        null,
                        "TOOL_TIMEOUT",
                        "Timed out after dispatch; side effect is unknown",
                        ToolFailureKind.FATAL.name(),
                        clock.instant()
                );
                boolean persisted = stateStore.compareAndSetToolExecution(
                        execution.taskId(),
                        execution.callId(),
                        Set.of(ToolExecutionStatus.RUNNING),
                        unknown
                );
                // UNKNOWN 已经成为持久化事实后才请求中断本地执行。Future.cancel(true)
                // 仅是协作式线程中断，不能作为外部副作用已经停止的证明。
                future.cancel(true);
                if (persisted) {
                    throw new ReconciliationRequiredException(
                            "Timed out non-idempotent tool requires reconciliation: "
                                    + execution.callId()
                    );
                }
                return resolvedResult(
                        execution.taskId(),
                        execution.callId(),
                        definition,
                        null
                );
            }

            boolean persisted = persistTerminal(
                    execution,
                    Set.of(ToolExecutionStatus.RUNNING),
                    timedOut,
                    ToolExecutionStatus.FAILED
            );
            // 对幂等工具同样先保存超时裁决，再释放本地执行资源，避免晚到成功覆盖。
            future.cancel(true);
            return persisted
                    ? timedOut
                    : resolvedResult(
                            execution.taskId(),
                            execution.callId(),
                            definition,
                            null
                    );
        }
    }

    /**
     * 创建运行中工具的 Future 包装对象。
     *
     * @param future 工具 Future
     * @param execution 工具账本
     * @param definition 工具定义
     * @param timing 处理器计时状态
     * @return Future 包装对象
     */
    private InvocationFuture runningFuture(
            Future<ToolResult> future,
            ToolExecutionRecord execution,
            ToolDefinition definition,
            InvocationTiming timing
    ) {
        return new InvocationFuture(future, execution, definition, timing, null);
    }

    /**
     * 为无需派发的即时结果创建已完成包装对象。
     *
     * @param result 即时工具结果
     * @return 已完成包装对象
     */
    private InvocationFuture completedFuture(ToolResult result) {
        return new InvocationFuture(null, null, null, null, result);
    }
}
