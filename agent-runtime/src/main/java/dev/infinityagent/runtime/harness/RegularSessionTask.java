package dev.infinityagent.runtime.harness;

import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.exception.MaximumStepsExceededException;
import dev.infinityagent.runtime.model.TranscriptMapper;
import dev.infinityagent.runtime.step.StepContextSnapshot;
import dev.infinityagent.runtime.step.TurnContextSnapshot;
import dev.infinityagent.runtime.step.WorldStateDiff;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.runtime.store.AgentStateStore;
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
import dev.infinityagent.model.output.ModelOutput;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelTextOutput;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.tool.execution.ToolResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 实现普通编码 Agent 的模型采样、工具执行和安全点循环。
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
        TurnContextSnapshot turnContext = TurnContextSnapshot.from(task, turn, thread);

        // 恢复时必须优先处理已经被模型声明、但尚未形成完整 Tool Result 的旧步骤。
        // 若直接发起新一轮采样，模型可能重复调用非幂等工具并扩大外部副作用。
        task = resumeIncompleteToolBatch(context, turnContext, task, cancellationSignal);
        WorldStateSnapshot previousWorldState = store
                .findLatestCompletedWorldStateSnapshot(task.id())
                .orElse(null);
        String finalText = "";

        int firstStep = task.lastCompletedStep() + 1;
        for (int stepNumber = firstStep; stepNumber <= task.maxSteps(); stepNumber++) {
            // 取消和 Steer 只在步骤安全点被吸收，避免在一批工具调用执行到一半时
            // 修改模型可见历史，从而破坏一次采样请求对应一个固定 Step 的不变量。
            cancellationSignal.throwIfCancellationRequested();
            drainSteeringInputs(store, turnContext, cancellationSignal);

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
            store.insertStep(persistedStep);
            // 在模型请求发出前先保存精确世界状态。进程即使在远程采样期间崩溃，
            // 恢复器仍能知道这个步骤实际向模型暴露了哪些环境与项目指令。
            store.saveWorldStateSnapshot(
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    step.stepId(),
                    step.worldState(),
                    context.clock().instant()
            );
            store.appendItem(
                    UUID.randomUUID(),
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    step.stepId(),
                    AgentItemType.STEP_STARTED,
                    EventPayloads.step(stepNumber, task.attempt(), step.fingerprint()),
                    context.clock().instant()
            );
            LOGGER.info(
                    "infinity.agent.step.started",
                    AgentLogContext.task(task.threadId(), task.turnId(), task.id())
                            .withStep(step.stepId()),
                    "step=" + stepNumber + " attempt=" + task.attempt()
                            + " snapshot=" + step.fingerprint()
            );

            try {
                WorldStateDiff worldStateDiff = step.worldState().diffFrom(previousWorldState);
                if (!worldStateDiff.isEmpty()) {
                    recordWorldStateChange(
                            store,
                            turnContext,
                            step,
                            worldStateDiff,
                            context.clock().instant()
                    );
                }
                previousWorldState = step.worldState();

                // 每次模型请求都从持久化 Transcript 重建，而不是依赖进程内消息列表。
                // 这样进程重启后可以得到与崩溃前一致的模型输入语义。
                List<TranscriptEntry> transcript = store.listThreadTranscript(task.threadId());
                ModelRequest request = new ModelRequest(
                        task.threadId(),
                        task.turnId(),
                        task.id(),
                        step.stepId(),
                        stepNumber,
                        1,
                        step.fingerprint(),
                        task.modelRef(),
                        TranscriptMapper.toModelMessages(transcript),
                        step.toolCatalog().modelDefinitions(),
                        task.parallelToolCalls(),
                        task.maxOutputTokens()
                );
                ModelStep modelStep = context.modelRuntime().invoke(request, cancellationSignal);
                List<ModelToolCallOutput> toolCalls = new ArrayList<>();

                for (ModelOutput output : modelStep.outputs()) {
                    if (output instanceof ModelTextOutput text) {
                        finalText = text.text();
                        appendAssistantText(store, turnContext, step, text.text(), context.clock().instant());
                    } else if (output instanceof ModelToolCallOutput toolCall) {
                        toolCalls.add(toolCall);
                        appendToolCall(store, turnContext, step, toolCall, toolCalls.size() - 1,
                                context.clock().instant());
                    }
                }

                if (!toolCalls.isEmpty()) {
                    // 模型一次响应可能包含多个工具调用。先完整持久化调用清单，再把步骤
                    // 切到 TOOLS_RUNNING，确保恢复器能够重建原始调用顺序和缺失结果。
                    persistedStep = withStepStatus(persistedStep, StepStatus.TOOLS_RUNNING,
                            context.clock().instant());
                    store.saveStep(persistedStep);
                    ToolBatchResult batch = context.toolRuntime().executeBatch(
                            step,
                            toolCalls,
                            cancellationSignal
                    );
                    // 工具可以并行执行，但 Observation 必须按模型原始 call 顺序回填，
                    // 防止不同完成时序改变下一次采样的上下文。
                    appendToolResultsInModelOrder(
                            store,
                            turnContext,
                            step,
                            toolCalls,
                            batch.orderedResults(),
                            context.clock().instant()
                    );
                    completeStep(store, task, persistedStep, stepNumber, context.clock().instant());
                    task = store.findTask(task.id()).orElseThrow();
                    continue;
                }

                if (modelStep.stopReason() == ModelStopReason.FINAL) {
                    completeStep(store, task, persistedStep, stepNumber, context.clock().instant());
                    task = store.findTask(task.id()).orElseThrow();
                    // 模型给出最终文本后仍可能有晚到的 Steer 输入。此时保持同一 Turn
                    // 继续采样，而不是向用户暴露一个已经过期的终态回答。
                    if (store.hasPendingInput(task.threadId(), task.turnId())) {
                        continue;
                    }
                    return new SessionTaskResult(finalText);
                }

                throw new IllegalStateException(
                        "模型步骤既没有工具调用也没有最终响应："
                                + modelStep.stopReason()
                );
            } catch (CancellationRequestedException cancelled) {
                store.saveStep(withStepStatus(persistedStep, StepStatus.ABORTED, context.clock().instant()));
                throw cancelled;
            } catch (RuntimeException failure) {
                store.saveStep(withStepStatus(persistedStep, StepStatus.FAILED, context.clock().instant()));
                throw failure;
            }
        }
        throw new MaximumStepsExceededException(task.maxSteps());
    }

    /**
     * 恢复上次进程中断时未完成的工具批次。
     *
     * <p>恢复仅重放缺少 Tool Result 的调用；具体能否重放由 ToolCallRuntime 根据
     * 持久化状态、调用身份和幂等性再次裁决。</p>
     */
    private static AgentTask resumeIncompleteToolBatch(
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
            return task;
        }

        List<TranscriptEntry> stepEntries = context.stateStore().listTaskTranscript(task.id()).stream()
                .filter(entry -> incomplete.id().equals(entry.stepId()))
                .toList();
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
            context.stateStore().saveStep(withStepStatus(
                    incomplete,
                    StepStatus.ABORTED,
                    context.clock().instant()
            ));
            return task;
        }

        java.util.Set<String> completedCallIds = stepEntries.stream()
                .filter(entry -> entry.type() == TranscriptEntryType.TOOL_RESULT)
                .map(TranscriptEntry::callId)
                .collect(java.util.stream.Collectors.toSet());
        List<ModelToolCallOutput> missing = calls.stream()
                .filter(call -> !completedCallIds.contains(call.callId()))
                .toList();
        if (!missing.isEmpty()) {
            // 使用步骤创建时的快照恢复工具目录和 Workspace 基线；如果目录或环境已经
            // 漂移，restore/ToolCallRuntime 会阻断执行并要求重新采样或人工对账。
            StepContextSnapshot restored = context.stepContextFactory().restore(turn, incomplete);
            ToolBatchResult batch = context.toolRuntime().executeBatch(
                    restored,
                    missing,
                    cancellationSignal
            );
            appendToolResultsInModelOrder(
                    context.stateStore(),
                    turn,
                    restored,
                    missing,
                    batch.orderedResults(),
                    context.clock().instant()
            );
        }
        completeStep(
                context.stateStore(),
                task,
                incomplete,
                incomplete.sequence(),
                context.clock().instant()
        );
        return context.stateStore().findTask(task.id()).orElseThrow();
    }

    /**
     * 把当前 Turn 的待处理 Steer 输入按入队顺序写入 Transcript。
     */
    private static void drainSteeringInputs(
            AgentStateStore store,
            TurnContextSnapshot turn,
            CancellationSignal cancellationSignal
    ) {
        cancellationSignal.throwIfCancellationRequested();
        List<QueuedInput> pending = store.drainInputs(turn.threadId(), turn.turnId());
        for (QueuedInput input : pending) {
            Instant now = input.createdAt();
            store.appendTranscript(
                    UUID.randomUUID(),
                    turn.threadId(),
                    turn.turnId(),
                    turn.taskId(),
                    null,
                    TranscriptEntryType.USER,
                    null,
                    null,
                    null,
                    input.content(),
                    now
            );
            store.appendItem(
                    UUID.randomUUID(),
                    turn.threadId(),
                    turn.turnId(),
                    turn.taskId(),
                    null,
                    AgentItemType.STEER_MESSAGE,
                    EventPayloads.text("inputId", input.publicId().toString()),
                    now
            );
        }
    }

    /**
     * 记录两次模型采样之间的世界状态变化，并按需注入新的开发者上下文。
     *
     * @param store 状态存储
     * @param turn 轮次快照
     * @param step 当前步骤快照
     * @param diff 相对于上一步快照的分区化变化
     * @param now 记录时间
     */
    private static void recordWorldStateChange(
            AgentStateStore store,
            TurnContextSnapshot turn,
            StepContextSnapshot step,
            WorldStateDiff diff,
            Instant now
    ) {
        store.appendItem(
                UUID.randomUUID(),
                turn.threadId(),
                turn.turnId(),
                turn.taskId(),
                step.stepId(),
                AgentItemType.WORLD_STATE_CHANGED,
                EventPayloads.worldStateChanged(
                        diff.previousHash(),
                        diff.currentHash(),
                        step.worldState().workspaceRevision()
                ),
                now
        );
        if (!diff.modelContext().isBlank()) {
            store.appendTranscript(
                    UUID.randomUUID(),
                    turn.threadId(),
                    turn.turnId(),
                    turn.taskId(),
                    step.stepId(),
                    TranscriptEntryType.DEVELOPER,
                    null,
                    null,
                    null,
                    diff.modelContext(),
                    now
            );
        }
    }

    /**
     * 同时把模型文本写入 Transcript 和用户可观察事件流。
     *
     * @param store 状态存储
     * @param turn 轮次快照
     * @param step 步骤快照
     * @param text 模型文本
     * @param now 记录时间
     */
    private static void appendAssistantText(
            AgentStateStore store,
            TurnContextSnapshot turn,
            StepContextSnapshot step,
            String text,
            Instant now
    ) {
        store.appendTranscript(
                UUID.randomUUID(), turn.threadId(), turn.turnId(), turn.taskId(), step.stepId(),
                TranscriptEntryType.ASSISTANT_TEXT, null, null, null, text, now
        );
        store.appendItem(
                UUID.randomUUID(), turn.threadId(), turn.turnId(), turn.taskId(), step.stepId(),
                AgentItemType.MODEL_TEXT, EventPayloads.text("text", text), now
        );
    }

    /**
     * 持久化模型声明的工具调用及其参数哈希和原始顺序。
     *
     * <p>原始参数正文只进入 Transcript/工具账本，不进入结构化日志。</p>
     *
     * @param store 状态存储
     * @param turn 轮次快照
     * @param step 步骤快照
     * @param call 工具调用
     * @param callIndex 模型响应中的调用顺序
     * @param now 记录时间
     */
    private static void appendToolCall(
            AgentStateStore store,
            TurnContextSnapshot turn,
            StepContextSnapshot step,
            ModelToolCallOutput call,
            int callIndex,
            Instant now
    ) {
        store.appendTranscript(
                UUID.randomUUID(), turn.threadId(), turn.turnId(), turn.taskId(), step.stepId(),
                TranscriptEntryType.ASSISTANT_TOOL_CALL,
                call.callId(), call.toolName(), null, call.argumentsJson(), now
        );
        store.appendItem(
                UUID.randomUUID(), turn.threadId(), turn.turnId(), turn.taskId(), step.stepId(),
                AgentItemType.TOOL_CALL,
                EventPayloads.toolCall(
                        call.callId(), call.toolName(), Hashing.sha256(call.argumentsJson()), callIndex
                ),
                now
        );
    }

    /**
     * 按模型原始 Tool Call 顺序持久化工具结果。
     */
    private static void appendToolResultsInModelOrder(
            AgentStateStore store,
            TurnContextSnapshot turn,
            StepContextSnapshot step,
            List<ModelToolCallOutput> calls,
            List<ToolResult> results,
            Instant now
    ) {
        if (calls.size() != results.size()) {
            throw new IllegalStateException("工具结果数量与工具调用数量不一致");
        }
        for (int index = 0; index < calls.size(); index++) {
            ModelToolCallOutput call = calls.get(index);
            ToolResult result = results.get(index);
            if (!call.callId().equals(result.callId())) {
                throw new IllegalStateException("工具结果顺序与模型调用顺序不一致");
            }
            store.appendTranscript(
                    UUID.randomUUID(), turn.threadId(), turn.turnId(), turn.taskId(), step.stepId(),
                    TranscriptEntryType.TOOL_RESULT,
                    call.callId(), call.toolName(), result.success(), result.modelOutput(), now
            );
        }
    }

    /**
     * 原子语义上完成步骤、推进任务进度并追加步骤完成事件。
     *
     * @param store 状态存储
     * @param task 当前任务
     * @param step 当前步骤
     * @param stepNumber 完成的步骤序号
     * @param now 完成时间
     */
    private static void completeStep(
            AgentStateStore store,
            AgentTask task,
            AgentStep step,
            int stepNumber,
            Instant now
    ) {
        store.saveStep(withStepStatus(step, StepStatus.COMPLETED, now));
        store.updateTaskProgress(task.id(), stepNumber, now);
        store.appendItem(
                UUID.randomUUID(), task.threadId(), task.turnId(), task.id(), step.id(),
                AgentItemType.STEP_COMPLETED,
                EventPayloads.step(stepNumber, step.taskAttempt(), step.snapshotFingerprint()),
                now
        );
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

}
