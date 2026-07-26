package dev.infinityagent.runtime.harness;

import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.exception.MaximumStepsExceededException;
import dev.infinityagent.runtime.exception.ModelConfigurationDriftException;
import dev.infinityagent.runtime.exception.ModelResponseTerminatedException;
import dev.infinityagent.runtime.model.TranscriptMapper;
import dev.infinityagent.runtime.step.StepContextSnapshot;
import dev.infinityagent.runtime.step.TurnContextSnapshot;
import dev.infinityagent.runtime.step.TurnConfigurationFingerprint;
import dev.infinityagent.runtime.step.WorldStateDiff;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.store.ItemWrite;
import dev.infinityagent.runtime.store.ModelOutputBatch;
import dev.infinityagent.runtime.store.ModelStepPreparation;
import dev.infinityagent.runtime.store.TranscriptWrite;
import dev.infinityagent.runtime.store.ToolObservationBatch;
import dev.infinityagent.runtime.support.Hashing;
import dev.infinityagent.runtime.tool.ToolBatchResult;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.task.QueuedInput;
import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.task.TaskKind;
import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.transcript.ProviderStateRef;
import dev.infinityagent.model.output.ModelOutput;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelTextOutput;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.model.output.ModelProviderStateOutput;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.tool.execution.ToolResult;

import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 实现普通 Agent Task 的模型采样、工具执行和安全点循环。
 */
public final class RegularSessionTask implements SessionTask {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(RegularSessionTask.class);
    /**
     * 返回该工作流对应的普通任务类型。
     *
     * @return 固定返回普通任务类型 {@link TaskKind#REGULAR}
     */
    @Override
    public TaskKind kind() {
        return TaskKind.REGULAR;
    }
    /**
     * 执行普通 Agent Turn 的采样循环。
     *
     * <p>每个循环步骤都固定一个 {@link StepContextSnapshot}，执行顺序为：恢复未完成
     * 工具批次、吸收 Steer 输入、捕获环境快照、调用模型、持久化输出、执行工具，
     * 最后再决定继续采样或结束 Turn。</p>
     *
     * @param context 任务执行上下文
     * @param cancellationSignal 协作式取消信号
     * @return SessionTask 最终结果
     */
    @Override
    public SessionTaskResult run(
            TaskExecutionContext context,
            CancellationSignal cancellationSignal
    ) {
        Objects.requireNonNull(context, "context 不能为空");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");

        AgentStateStore store = context.stateStore();
        AgentTask task = store.findTask(context.taskId())
                .orElseThrow(() -> new IllegalArgumentException("未知任务：" + context.taskId()));
        UUID turnId = task.turnId();
        AgentTurn turn = store.findTurn(turnId)
                .orElseThrow(() -> new IllegalStateException("缺少 Turn：" + turnId));
        UUID threadId = task.threadId();
        dev.infinityagent.domain.thread.AgentThread thread = store.findThread(threadId)
                .orElseThrow(() -> new IllegalStateException("缺少 Thread：" + threadId));
        ModelInfo modelInfo = context.modelSnapshotResolver().resolve(task);
        String currentConfigurationFingerprint = TurnConfigurationFingerprint.calculate(
                task.modelSnapshot(),
                thread.workspaceRef(),
                task.maxSteps(),
                task.maxOutputTokens(),
                task.parallelToolCalls()
        );
        if (!task.configurationFingerprint().equals(currentConfigurationFingerprint)) {
            // 任务恢复时不能静默采用目录中的新 ModelInfo；协议或能力变化必须创建新 Turn。
            throw new ModelConfigurationDriftException(
                    task.id(),
                    dev.infinityagent.runtime.exception.ModelConfigurationDriftKind
                            .TASK_CONFIGURATION_CHANGED
            );
        }
        TurnContextSnapshot turnContext = TurnContextSnapshot.from(
                task,
                turn,
                thread,
                modelInfo
        );

        // 恢复时必须优先处理已经被模型声明、但尚未形成完整 Tool Result 的旧步骤。
        // 若直接发起新一轮采样，模型可能重复调用非幂等工具并扩大外部副作用。
        IncompleteStepResume resume = resumeIncompleteStep(
                context, turnContext, task, cancellationSignal
        );
        task = resume.task();
        if (resume.finalText().isPresent()) {
            // FINAL_READY 表示模型完整响应已经提交。恢复路径只重建最终结果并交还
            // Harness 原子收口，不能再次采样或提前完成 Step，否则会重复模型侧成本
            // 或重新引入 Step 与聚合分离提交的崩溃窗口。
            return new SessionTaskResult(
                    resume.finalStepId().orElseThrow(),
                    resume.finalText().orElseThrow()
            );
        }
        WorldStateSnapshot previousWorldState = store
                .findLatestCompletedWorldStateSnapshot(task.id())
                .orElse(null);
        List<TranscriptEntry> taskTranscript = store.listTaskTranscript(task.id());
        TranscriptEntryType initialInputType = turnContext.initialInputKind()
                == dev.infinityagent.domain.turn.TurnInputKind.USER
                ? TranscriptEntryType.USER
                : TranscriptEntryType.INTERNAL_CONTEXT;
        boolean initialUserRecorded = taskTranscript.stream()
                .anyMatch(entry -> entry.type() == initialInputType);
        boolean canDrainPendingInput = containsCompletedSampling(taskTranscript);

        // 崩溃留下的 ABORTED 或 FINAL_READY Step 也占用采样序号。只依据
        // lastCompletedStep 会在恢复 attempt 中重用旧序号，撞上数据库唯一键。
        int firstStep = store.listSteps(task.id()).stream()
                .mapToInt(AgentStep::sequence)
                .max()
                .orElse(0) + 1;
        for (int stepNumber = firstStep; stepNumber <= task.maxSteps(); stepNumber++) {
            // 取消和 Steer 只在步骤安全点被吸收，避免在一批工具调用执行到一半时
            // 修改模型可见历史，从而破坏一次采样请求对应一个固定 Step 的不变量。
            cancellationSignal.throwIfCancellationRequested();
            if (canDrainPendingInput) {
                // 与 Codex 的 can_drain_pending_input 一致：新 Turn 的首条用户输入必须
                // 至少被采样一次，之后才允许把并发到达的 Steer 合入模型历史。
                drainSteeringInputs(
                        store, turnContext, cancellationSignal, context.clock().instant()
                );
            }

            // Codex 只在 Turn/Step 安全点执行自动压缩。此时没有工具批次处于半完成
            // 状态，Replacement History 安装后再捕获 Step 快照，可以保证本次模型
            // 请求读取到“摘要 + 尾部”的完整新历史，而不会切断工具调用配对。
            context.compactionRuntime().compactIfNeeded(task, modelInfo, cancellationSignal);

            // Step 快照固定本次采样可见的工具目录、Workspace 版本和上下文指纹。
            // 后续写工具会用该快照检测任务漂移，不能直接读取随时变化的全局配置。
            StepContextSnapshot step = context.stepContextFactory().capture(
                    turnContext,
                    stepNumber,
                    task.attempt()
            );
            AgentStep persistedStep = new AgentStep(
                    step.stepId(),
                    task.id(),
                    stepNumber,
                    task.attempt(),
                    StepStatus.MODEL_RUNNING,
                    step.fingerprint(),
                    step.toolCatalog().hash(),
                    step.worldState().hash(),
                    step.worldState().workspaceRevision(),
                    context.clock().instant(),
                    context.clock().instant()
            );
            WorldStateDiff worldStateDiff = step.worldState().diffFrom(previousWorldState);
            Instant preparedAt = context.clock().instant();
            List<TranscriptWrite> preparationTranscripts = new ArrayList<>();
            List<ItemWrite> preparationItems = new ArrayList<>();
            preparationItems.add(new ItemWrite(
                    UUID.randomUUID(), AgentItemType.STEP_STARTED,
                    EventPayloads.step(stepNumber, task.attempt(), step.fingerprint()), preparedAt
            ));
            if (!worldStateDiff.isEmpty()) {
                preparationItems.add(new ItemWrite(
                        UUID.randomUUID(), AgentItemType.WORLD_STATE_CHANGED,
                        EventPayloads.worldStateChanged(
                                worldStateDiff.previousHash(), worldStateDiff.currentHash(),
                                step.worldState().workspaceRevision()
                        ),
                        preparedAt
                ));
                if (!worldStateDiff.modelContext().isBlank()) {
                    preparationTranscripts.add(new TranscriptWrite(
                            UUID.randomUUID(), TranscriptEntryType.CONTEXT,
                            null, null, null, worldStateDiff.modelContext(), preparedAt
                    ));
                }
            }
            if (!initialUserRecorded) {
                // Codex 先记录初始上下文，再记录 fresh user input。两条历史与 Step 快照
                // 一起提交，保证进程在模型调用前退出时也不会留下错误顺序或半状态。
                preparationTranscripts.add(new TranscriptWrite(
                        UUID.randomUUID(),
                        initialInputType,
                        null, null, null, turnContext.originalUserInput(), preparedAt
                ));
            }
            // Step、不可变世界状态和其 CONTEXT 差异必须在模型请求前一次提交。
            // 恢复器不会再观察到只有 Step 头、缺少快照或缺少上下文片段的半状态。
            boolean prepared = store.prepareModelStep(
                    task.threadId(), task.turnId(), task.id(), task.attempt(),
                    new ModelStepPreparation(
                            persistedStep, step.worldState(), preparationTranscripts,
                            preparationItems, preparedAt
                    )
            );
            if (!prepared) {
                throw new IllegalStateException("准备模型步骤时 task attempt 已失效：" + task.id());
            }
            initialUserRecorded = true;
            LOGGER.info(
                    "infinity.agent.step.started",
                    AgentLogContext.task(task.threadId(), task.turnId(), task.id())
                            .withStep(step.stepId()),
                    "step=" + stepNumber + " attempt=" + task.attempt()
                            + " snapshot=" + step.fingerprint()
            );

            try {
                previousWorldState = step.worldState();

                ModelStep modelStep = sampleModel(
                        context,
                        turnContext,
                        task,
                        step,
                        stepNumber,
                        cancellationSignal
                );
                // 一次完整 sampling response 返回后，下一轮才可以吸收 pending Steer。
                canDrainPendingInput = true;
                CollectedModelOutput collected = collectModelOutput(context, modelStep);
                rejectAbnormalModelResponse(
                        context,
                        task,
                        step,
                        stepNumber,
                        modelStep,
                        collected
                );

                if (modelStep.stopReason() == ModelStopReason.TOOL_CALLS) {
                    if (collected.toolCalls().isEmpty()) {
                        throw new IllegalStateException("模型声明需要工具，但响应中没有工具调用");
                    }
                    persistedStep = persistToolCallBatch(
                            store,
                            context,
                            task,
                            step,
                            persistedStep,
                            collected
                    );
                    ToolBatchResult batch = context.toolRuntime().executeBatch(
                            step,
                            collected.toolCalls(),
                            cancellationSignal
                    );
                    // 工具可以并行执行，但 Observation 必须按模型原始 call 顺序回填，
                    // 防止不同完成时序改变下一次采样的上下文。
                    commitToolResultsAndCompleteStep(
                            store,
                            task,
                            persistedStep,
                            collected.toolCalls(),
                            batch.orderedResults(),
                            context.clock().instant()
                    );
                    task = store.findTask(task.id()).orElseThrow();
                    continue;
                }

                if (modelStep.stopReason() == ModelStopReason.FINAL) {
                    if (!collected.toolCalls().isEmpty()) {
                        throw new IllegalStateException("模型声明最终响应时仍包含工具调用");
                    }
                    Instant finalReadyAt = context.clock().instant();
                    persistedStep = persistFinalOutput(
                            store,
                            task,
                            step,
                            persistedStep,
                            collected,
                            finalReadyAt
                    );
                    // FINAL_READY 到 Step 完成、任务进度更新和聚合收口必须由 Harness
                    // 交给存储层在一个事务中裁决。这里不能先 completeStep，否则进程
                    // 在 Harness 收口前崩溃会留下无法判断是否还需处理 Steer 的中间事实。
                    return new SessionTaskResult(step.stepId(), collected.responseText());
                }

                throw new IllegalStateException(
                        "模型步骤既没有工具调用也没有最终响应："
                                + modelStep.stopReason()
                );
            } catch (CancellationRequestedException cancelled) {
                store.saveStep(
                        withStepStatus(persistedStep, StepStatus.ABORTED, context.clock().instant()),
                        task.attempt()
                );
                throw cancelled;
            } catch (ModelResponseTerminatedException terminated) {
                // 该异常携带尚未提交的失败输出，必须原样交给 Harness 的聚合事务。
                // 这里不能先把 Step 单独写成 FAILED，否则会重新引入崩溃后重采样窗口。
                throw terminated;
            } catch (RuntimeException failure) {
                if (persistedStep.status() != StepStatus.FINAL_READY
                        && persistedStep.status() != StepStatus.FAILED) {
                    // FINAL_READY 已经是可恢复的最终响应事实。后续生命周期收口失败时
                    // 不能把它覆盖成 FAILED，否则恢复器只能再次调用模型。
                    store.saveStep(
                            withStepStatus(
                                    persistedStep, StepStatus.FAILED, context.clock().instant()
                            ),
                            task.attempt()
                    );
                }
                throw failure;
            }
        }
        throw new MaximumStepsExceededException(task.maxSteps());
    }

    /**
     * 从持久化 Transcript 构建本次采样请求并调用模型运行时。
     *
     * <p>该阶段对应 Codex Regular Task 的 sampling 边界。模型输入不能依赖 JVM 内消息
     * 列表，否则进程恢复后无法重建与崩溃前相同的请求语义。</p>
     *
     * @param context 当前任务执行依赖
     * @param turn 当前 Turn 固定上下文
     * @param task 当前任务
     * @param step 当前 Step 固定快照
     * @param stepNumber 当前采样序号
     * @param cancellationSignal 协作式取消信号
     * @return Provider 无关的完整模型步骤
     */
    private static ModelStep sampleModel(
            TaskExecutionContext context,
            TurnContextSnapshot turn,
            AgentTask task,
            StepContextSnapshot step,
            int stepNumber,
            CancellationSignal cancellationSignal
    ) {
        List<TranscriptEntry> transcript = context.stateStore()
                .listThreadTranscript(task.threadId());
        ModelRequest request = new ModelRequest(
                task.threadId(),
                task.turnId(),
                task.id(),
                step.stepId(),
                stepNumber,
                task.attempt(),
                1,
                step.fingerprint(),
                task.modelRef(),
                turn.modelInfo(),
                turn.modelInfo().baseInstructions(),
                TranscriptMapper.toModelMessages(transcript),
                step.toolCatalog().modelDefinitions(),
                task.maxOutputTokens()
        );
        Instant startedAt = context.clock().instant();
        ModelStep result = context.modelRuntime().invoke(request, cancellationSignal);
        Duration elapsed = Duration.between(startedAt, context.clock().instant());
        try {
            // Goal 使用量属于可选生命周期扩展。记账绑定当前 Step 的持久化 Goal
            // fence；扩展失败不能伪造模型调用失败并触发重复付费重试。
            context.goalUsageTracker().record(step, result.usage(), elapsed);
        } catch (RuntimeException accountingFailure) {
            LOGGER.warn(
                    "infinity.agent.goal.usage_accounting_failed",
                    AgentLogContext.task(task.threadId(), task.turnId(), task.id())
                            .withStep(step.stepId()),
                    "errorType=" + accountingFailure.getClass().getSimpleName()
            );
        }
        return result;
    }

    /**
     * 把一次模型响应整理成待持久化输出和待执行工具清单。
     *
     * <p>该阶段只分类完整 Provider 输出，不产生工具副作用。Tool Call 必须等停止原因
     * 明确为 {@link ModelStopReason#TOOL_CALLS} 后，才能作为完整批次写入 Transcript。</p>
     *
     * @param context 当前任务执行依赖
     * @param modelStep 完整模型响应
     * @return 已分类输出；所有类型共同保持模型原始全局顺序
     */
    private static CollectedModelOutput collectModelOutput(
            TaskExecutionContext context,
            ModelStep modelStep
    ) {
        List<ModelToolCallOutput> toolCalls = new ArrayList<>();
        List<TranscriptWrite> outputTranscripts = new ArrayList<>();
        List<ItemWrite> outputItems = new ArrayList<>();
        StringBuilder responseText = new StringBuilder();
        int textOutputCount = 0;
        int providerStateOutputCount = 0;

        for (ModelOutput output : modelStep.outputs()) {
            if (output instanceof ModelTextOutput text) {
                textOutputCount++;
                responseText.append(text.text());
                Instant outputAt = context.clock().instant();
                outputTranscripts.add(new TranscriptWrite(
                        UUID.randomUUID(), TranscriptEntryType.ASSISTANT_TEXT,
                        null, null, null, text.text(), outputAt
                ));
                outputItems.add(new ItemWrite(
                        UUID.randomUUID(), AgentItemType.MODEL_TEXT,
                        EventPayloads.text("text", text.text()), outputAt
                ));
            } else if (output instanceof ModelToolCallOutput toolCall) {
                if (modelStep.stopReason() != ModelStopReason.TOOL_CALLS) {
                    // Runtime 的类型化事件裁决应当已经阻止该组合；这里保留第二道不变量，
                    // 防止未来网关回归把半截或矛盾 Tool Call 写入 Transcript。
                    throw new IllegalStateException("非 TOOL_CALLS 终态包含工具调用");
                }
                int callIndex = toolCalls.size();
                toolCalls.add(toolCall);
                Instant outputAt = context.clock().instant();
                outputTranscripts.add(new TranscriptWrite(
                        UUID.randomUUID(), TranscriptEntryType.ASSISTANT_TOOL_CALL,
                        toolCall.callId(), toolCall.toolName(), null,
                        toolCall.argumentsJson(), outputAt
                ));
                outputItems.add(new ItemWrite(
                        UUID.randomUUID(), AgentItemType.TOOL_CALL,
                        EventPayloads.toolCall(
                                toolCall.callId(),
                                toolCall.toolName(),
                                Hashing.sha256(toolCall.argumentsJson()),
                                callIndex
                        ),
                        outputAt
                ));
            } else if (output instanceof ModelProviderStateOutput providerState) {
                providerStateOutputCount++;
                Instant outputAt = context.clock().instant();
                outputTranscripts.add(new TranscriptWrite(
                        UUID.randomUUID(),
                        TranscriptEntryType.PROVIDER_STATE,
                        null,
                        null,
                        null,
                        new ProviderStateRef(
                                providerState.providerId(),
                                providerState.protocol().name(),
                                providerState.stateType(),
                                providerState.replayable()
                        ),
                        providerState.rawPayload(),
                        outputAt
                ));
            }
        }
        return new CollectedModelOutput(
                List.copyOf(toolCalls),
                List.copyOf(outputTranscripts),
                List.copyOf(outputItems),
                responseText.toString(),
                textOutputCount,
                providerStateOutputCount
        );
    }

    /**
     * 拒绝 MAX_OUTPUT 或 FAILED 等非正常采样终点。
     *
     * <p>供应商已经给出停止事实，因此该路径不能回到模型传输重试。已完整形成的文本和
     * Provider State 随异常交给 Harness 原子收口，未完成 Tool Call 被明确忽略。</p>
     *
     * @param context 当前任务执行依赖
     * @param task 当前任务
     * @param step 当前 Step 固定快照
     * @param stepNumber 当前采样序号
     * @param modelStep 完整模型响应
     * @param collected 已分类模型输出
     */
    private static void rejectAbnormalModelResponse(
            TaskExecutionContext context,
            AgentTask task,
            StepContextSnapshot step,
            int stepNumber,
            ModelStep modelStep,
            CollectedModelOutput collected
    ) {
        if (modelStep.stopReason() != ModelStopReason.MAX_OUTPUT
                && modelStep.stopReason() != ModelStopReason.FAILED) {
            return;
        }

        Instant failedAt = context.clock().instant();
        ModelResponseTerminatedException terminated = new ModelResponseTerminatedException(
                modelStep.stopReason(),
                step.stepId(),
                collected.outputTranscripts(),
                collected.outputItems(),
                failedAt
        );
        LOGGER.warn(
                "infinity.agent.model.response_terminated",
                AgentLogContext.task(task.threadId(), task.turnId(), task.id())
                        .withStep(step.stepId()),
                "step=" + stepNumber
                        + " attempt=" + task.attempt()
                        + " errorCode=" + terminated.errorCode()
                        + " textItems=" + collected.textOutputCount()
                        + " providerStateItems=" + collected.providerStateOutputCount()
                        + " ignoredToolCalls=" + collected.toolCalls().size()
        );
        throw terminated;
    }

    /**
     * 原子持久化完整 Tool Call 批次，并把 Step 推进到工具执行阶段。
     *
     * @param store 状态存储
     * @param context 当前任务执行依赖
     * @param task 当前任务
     * @param step 当前 Step 固定快照
     * @param persistedStep 当前持久化 Step
     * @param collected 已分类模型输出
     * @return 状态为 TOOLS_RUNNING 的 Step 副本
     */
    private static AgentStep persistToolCallBatch(
            AgentStateStore store,
            TaskExecutionContext context,
            AgentTask task,
            StepContextSnapshot step,
            AgentStep persistedStep,
            CollectedModelOutput collected
    ) {
        // 一次响应的全部调用必须先形成持久化事实，随后工具才允许跨过派发边界。
        Instant batchCompletedAt = context.clock().instant();
        boolean batchPersisted = store.persistModelOutputBatch(new ModelOutputBatch(
                task.id(), step.stepId(), task.attempt(), StepStatus.MODEL_RUNNING,
                StepStatus.TOOLS_RUNNING,
                collected.outputTranscripts(),
                collected.outputItems(),
                batchCompletedAt
        ));
        if (!batchPersisted) {
            throw new IllegalStateException("模型输出批次失去 task attempt 写入权");
        }
        return withStepStatus(persistedStep, StepStatus.TOOLS_RUNNING, batchCompletedAt);
    }

    /**
     * 原子持久化最终模型输出，并把 Step 推进到等待 Harness 收口的 FINAL_READY。
     *
     * @param store 状态存储
     * @param task 当前任务
     * @param step 当前 Step 固定快照
     * @param persistedStep 当前持久化 Step
     * @param collected 已分类模型输出
     * @param now 最终响应完成时间
     * @return 状态为 FINAL_READY 的 Step 副本
     */
    private static AgentStep persistFinalOutput(
            AgentStateStore store,
            AgentTask task,
            StepContextSnapshot step,
            AgentStep persistedStep,
            CollectedModelOutput collected,
            Instant now
    ) {
        boolean batchPersisted = store.persistModelOutputBatch(new ModelOutputBatch(
                task.id(), step.stepId(), task.attempt(), StepStatus.MODEL_RUNNING,
                StepStatus.FINAL_READY,
                collected.outputTranscripts(),
                collected.outputItems(),
                now
        ));
        if (!batchPersisted) {
            throw new IllegalStateException("最终模型输出失去 task attempt 写入权");
        }
        return withStepStatus(persistedStep, StepStatus.FINAL_READY, now);
    }

    /**
     * 恢复上次进程中断时未完成的采样步骤。
     *
     * <p>FINAL_READY 直接使用持久化文本收口；工具批次只重放缺少 Tool Result 的调用；
     * 尚未形成任何模型输出的 MODEL_RUNNING 步骤会终止为 ABORTED，并分配新序号重新采样。
     * 具体工具能否重放由 ToolCallRuntime 根据持久化状态、调用身份和幂等性再次裁决。</p>
     */
    private static IncompleteStepResume resumeIncompleteStep(
            TaskExecutionContext context,
            TurnContextSnapshot turn,
            AgentTask task,
            CancellationSignal cancellationSignal
    ) {
        List<AgentStep> steps = context.stateStore().listSteps(task.id());
        AgentStep incomplete = steps.stream()
                .filter(step -> step.status() != StepStatus.COMPLETED
                        && step.status() != StepStatus.FAILED
                        && step.status() != StepStatus.ABORTED)
                .reduce((left, right) -> right)
                .orElse(null);
        if (incomplete == null) {
            return IncompleteStepResume.continueWith(task);
        }

        List<TranscriptEntry> stepEntries = context.stateStore().listTaskTranscript(task.id()).stream()
                .filter(entry -> incomplete.id().equals(entry.stepId()))
                .toList();
        if (incomplete.status() == StepStatus.FINAL_READY) {
            String finalText = stepEntries.stream()
                    .filter(entry -> entry.type() == TranscriptEntryType.ASSISTANT_TEXT)
                    .map(TranscriptEntry::content)
                    .collect(java.util.stream.Collectors.joining());
            LOGGER.info(
                    "infinity.agent.recovery.final_ready_resumed",
                    AgentLogContext.task(task.threadId(), task.turnId(), task.id())
                            .withStep(incomplete.id()),
                    "step=" + incomplete.sequence() + " attempt=" + task.attempt()
            );
            // 恢复路径只重建已持久化的模型结果，不提前完成 Step。最终 Step 与
            // Task/Turn/Thread 仍由 finalizeFinalResponse 在单一事务中统一收口。
            return IncompleteStepResume.finalReady(task, incomplete.id(), finalText);
        }
        List<ModelToolCallOutput> calls = stepEntries.stream()
                .filter(entry -> entry.type() == TranscriptEntryType.ASSISTANT_TOOL_CALL)
                .map(entry -> new ModelToolCallOutput(
                        entry.callId(),
                        entry.toolName(),
                        entry.content()
                ))
                .toList();
        if (calls.isEmpty()) {
            // MODEL_RUNNING 阶段尚未持久化任何工具调用，无法安全续接原采样流。
            // 将旧步骤终结为 ABORTED，下一步骤会基于完整 Transcript 重新采样。
            context.stateStore().saveStep(
                    withStepStatus(incomplete, StepStatus.ABORTED, context.clock().instant()),
                    task.attempt()
            );
            return IncompleteStepResume.continueWith(task);
        }

        java.util.Set<String> completedCallIds = stepEntries.stream()
                .filter(entry -> entry.type() == TranscriptEntryType.TOOL_RESULT)
                .map(TranscriptEntry::callId)
                .collect(java.util.stream.Collectors.toSet());
        List<ModelToolCallOutput> missing = calls.stream()
                .filter(call -> !completedCallIds.contains(call.callId()))
                .toList();
        if (!completedCallIds.isEmpty()) {
            // 新提交协议中 Tool Result 与 Step 完成不可分割。这里出现结果但 Step 未完成，
            // 只能来自旧版本半批次或人工损坏；在重新执行任何遗漏工具前必须 fail-closed。
            throw new IllegalStateException("Incomplete Step contains a partial tool result batch");
        }
        if (!missing.isEmpty()) {
            // 使用步骤创建时的快照恢复工具目录和 Workspace 基线；如果目录或环境已经
            // 漂移，restore/ToolCallRuntime 会阻断执行并要求重新采样或人工对账。
            StepContextSnapshot restored = context.stepContextFactory().restore(turn, incomplete);
            ToolBatchResult batch = context.toolRuntime().executeBatch(
                    restored,
                    missing,
                    cancellationSignal
            );
            commitToolResultsAndCompleteStep(
                    context.stateStore(),
                    task,
                    incomplete,
                    missing,
                    batch.orderedResults(),
                    context.clock().instant()
            );
            return IncompleteStepResume.continueWith(
                    context.stateStore().findTask(task.id()).orElseThrow()
            );
        }
        throw new IllegalStateException("Tool Step has neither pending calls nor committed results");
    }

    /**
     * 判断当前任务是否已经完整收到过一次模型采样结果。
     *
     * <p>Codex 在 fresh input 完成第一次 sampling 前不会抽取 pending input。这里使用
     * 已持久化的 Assistant/Provider 输出作为跨进程事实，而不是依赖 JVM 内布尔值。</p>
     *
     * @param transcript 当前任务的持久化模型历史
     * @return 已经完整持久化过模型响应时返回 {@code true}
     */
    private static boolean containsCompletedSampling(List<TranscriptEntry> transcript) {
        return transcript.stream().anyMatch(entry ->
                entry.type() == TranscriptEntryType.ASSISTANT_TEXT
                        || entry.type() == TranscriptEntryType.ASSISTANT_TOOL_CALL
                        || entry.type() == TranscriptEntryType.PROVIDER_STATE
        );
    }

    /**
     * 把当前 Turn 的待处理 Steer 输入按入队顺序写入 Transcript。
     */
    private static void drainSteeringInputs(
            AgentStateStore store,
            TurnContextSnapshot turn,
            CancellationSignal cancellationSignal,
            Instant now
    ) {
        cancellationSignal.throwIfCancellationRequested();
        // durable inbox 在一个存储事务中完成 PENDING→CLAIMED→APPLIED，并同时追加
        // USER/INTERNAL_CONTEXT Transcript 与 STEER Item。方法返回时不能再次手工追加，否则同一输入
        // 会在模型历史中出现两次。
        store.applyPendingInputs(
                turn.threadId(), turn.turnId(), turn.taskId(), turn.taskAttempt(),
                now
        );
    }

    /**
     * 按模型原始 Tool Call 顺序原子提交工具结果并完成 Step。
     *
     * <p>该方法不再逐条调用 {@code appendTranscript}。结果、Step 状态、任务进度和
     * 完成事件由 Store 在同一事务中提交，从而保证进程恢复不会重复追加 Tool Result。</p>
     *
     * @param store 状态存储
     * @param task 当前任务
     * @param persistedStep 已进入工具执行状态的 Step
     * @param calls 模型原始工具调用顺序
     * @param results 与调用顺序一一对应的工具结果
     * @param now 提交时间
     */
    private static void commitToolResultsAndCompleteStep(
            AgentStateStore store,
            AgentTask task,
            AgentStep persistedStep,
            List<ModelToolCallOutput> calls,
            List<ToolResult> results,
            Instant now
    ) {
        if (calls.size() != results.size()) {
            throw new IllegalStateException("工具结果数量与工具调用数量不一致");
        }
        List<TranscriptWrite> observations = new ArrayList<>(calls.size());
        for (int index = 0; index < calls.size(); index++) {
            ModelToolCallOutput call = calls.get(index);
            ToolResult result = results.get(index);
            if (!call.callId().equals(result.callId())) {
                throw new IllegalStateException("工具结果顺序与模型调用顺序不一致");
            }
            observations.add(new TranscriptWrite(
                    UUID.randomUUID(),
                    TranscriptEntryType.TOOL_RESULT,
                    call.callId(),
                    call.toolName(),
                    result.success(),
                    result.modelOutput(),
                    now
            ));
        }
        AgentStep completed = withStepStatus(persistedStep, StepStatus.COMPLETED, now);
        boolean persisted = store.commitToolObservationBatch(new ToolObservationBatch(
                completed,
                task.attempt(),
                observations,
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.STEP_COMPLETED,
                        EventPayloads.step(
                                persistedStep.sequence(),
                                persistedStep.taskAttempt(),
                                persistedStep.snapshotFingerprint()
                        ),
                        now
                ),
                now
        ));
        if (!persisted) {
            throw new IllegalStateException("步骤完成时 task attempt 已失效：" + task.id());
        }
    }

    /**
     * 基于不可变步骤创建状态更新后的副本。
     *
     * @param step 原步骤
     * @param status 新状态
     * @param now 更新时间
     * @return 更新后的步骤
     */
    private static AgentStep withStepStatus(AgentStep step, StepStatus status, Instant now) {
        return new AgentStep(
                step.id(), step.taskId(), step.sequence(), step.taskAttempt(), status,
                step.snapshotFingerprint(), step.toolCatalogHash(), step.worldStateHash(),
                step.workspaceRevision(), step.createdAt(), now
        );
    }

    /**
     * 保存一次完整模型响应按 Runtime 语义分类后的结果。
     *
     * <p>该记录是 Agent Loop 的阶段数据，不是新的领域模型。它把响应解析与后续的
     * 停止原因裁决分开，避免主循环同时维护多个彼此相关的可变集合。</p>
     *
     * @param toolCalls 保持模型原始顺序的工具调用
     * @param outputTranscripts 按模型全局输出顺序形成的持久化历史
     * @param outputItems 按模型全局输出顺序形成的生命周期事件
     * @param responseText 拼接后的最终文本
     * @param textOutputCount 文本输出项数量
     * @param providerStateOutputCount Provider State 输出项数量
     */
    private record CollectedModelOutput(
            List<ModelToolCallOutput> toolCalls,
            List<TranscriptWrite> outputTranscripts,
            List<ItemWrite> outputItems,
            String responseText,
            int textOutputCount,
            int providerStateOutputCount
    ) {
    }

    /**
     * 表示恢复未完成 Step 后，是继续采样还是直接使用已提交的最终响应收口任务。
     *
     * @param task 恢复后的当前任务
     * @param finalStepId FINAL_READY 时等待原子收口的步骤标识；继续采样时为空
     * @param finalText FINAL_READY 时已经持久化的最终文本；继续采样时为空
     */
    private record IncompleteStepResume(
            AgentTask task,
            Optional<UUID> finalStepId,
            Optional<String> finalText
    ) {
        /** 创建继续采样的恢复结果。 */
        private static IncompleteStepResume continueWith(AgentTask task) {
            return new IncompleteStepResume(task, Optional.empty(), Optional.empty());
        }

        /** 创建不再调用模型、直接收口最终响应的恢复结果。 */
        private static IncompleteStepResume finalReady(
                AgentTask task,
                UUID finalStepId,
                String finalText
        ) {
            return new IncompleteStepResume(
                    task,
                    Optional.of(finalStepId),
                    Optional.of(finalText)
            );
        }
    }

}
