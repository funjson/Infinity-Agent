package dev.infinityagent.model.openai.stream;

import com.openai.core.http.AsyncStreamResponse;
import com.openai.helpers.ResponseAccumulator;
import com.openai.models.responses.Response;
import com.openai.models.responses.ResponseFunctionCallArgumentsDeltaEvent;
import com.openai.models.responses.ResponseFunctionToolCall;
import com.openai.models.responses.ResponseOutputItem;
import com.openai.models.responses.ResponseOutputItemAddedEvent;
import com.openai.models.responses.ResponseOutputItemDoneEvent;
import com.openai.models.responses.ResponseStreamEvent;
import com.openai.models.responses.ResponseTextDeltaEvent;
import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.domain.cancellation.CancellationRegistration;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.openai.error.OpenAiErrorMapper;
import dev.infinityagent.model.output.ModelOutput;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.stream.ModelOutputItemCompleted;
import dev.infinityagent.model.stream.ModelResponseCompleted;
import dev.infinityagent.model.stream.ModelResponseEvent;
import dev.infinityagent.model.stream.ModelResponseStream;
import dev.infinityagent.model.stream.ModelResponseTerminated;
import dev.infinityagent.model.stream.ModelStreamContext;
import dev.infinityagent.model.stream.ModelTextDelta;
import dev.infinityagent.model.stream.ModelToolArgumentsDelta;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.function.Function;

/**
 * 把 Responses API 的 SDK 流转换为 Runtime 主动拉取的类型化模型事件。
 *
 * <p>{@code output_item.done} 会立即形成 {@link ModelOutputItemCompleted}；文本和工具参数
 * delta 只形成瞬时事件；只有 {@code response.completed/failed/incomplete} 才形成 sampling
 * 终态。物理 EOF 不会被本类伪装成完成。</p>
 */
public final class ResponsesStreamAssembler implements ModelResponseStream {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(
            ResponsesStreamAssembler.class
    );

    private final AsyncSdkEventCursor<ResponseStreamEvent> cursor;
    private final ResponseAccumulator accumulator = ResponseAccumulator.create();
    private final ModelStreamContext context;
    private final AgentLogContext logContext;
    private final Function<ResponseOutputItem, List<ModelOutput>> outputMapper;
    private final Function<Response, ModelStep> terminalMapper;
    private final Queue<ModelResponseEvent> readyEvents = new ArrayDeque<>();
    private final Map<Long, ToolIdentity> toolIdentities = new HashMap<>();
    private final Map<Long, List<String>> pendingArgumentDeltas = new HashMap<>();
    private final Map<Long, CompletedItem> pendingCompletedItems = new HashMap<>();
    private final List<ModelOutput> completedOutputs = new ArrayList<>();

    private long nextSequence;
    private long nextCompletedOutputIndex;
    private boolean terminalReceived;
    private volatile boolean closed;

    /**
     * 创建 Responses 事件流适配器。
     *
     * @param source SDK 流式响应
     * @param request 当前模型请求
     * @param outputMapper 单个完整供应商输出项的 Provider 无关映射器
     * @param terminalMapper 最终 Response 的状态校验与停止原因映射器
     */
    public ResponsesStreamAssembler(
            AsyncStreamResponse<ResponseStreamEvent> source,
            ModelRequest request,
            Function<ResponseOutputItem, List<ModelOutput>> outputMapper,
            Function<Response, ModelStep> terminalMapper
    ) {
        this.cursor = new AsyncSdkEventCursor<>(
                Objects.requireNonNull(source, "source 不能为空")
        );
        this.context = ModelStreamContext.from(Objects.requireNonNull(request, "request 不能为空"));
        this.logContext = AgentLogContext
                .task(request.threadId(), request.turnId(), request.taskId())
                .withStep(request.stepId());
        this.outputMapper = Objects.requireNonNull(outputMapper, "outputMapper 不能为空");
        this.terminalMapper = Objects.requireNonNull(terminalMapper, "terminalMapper 不能为空");
    }

    /**
     * 拉取下一条归一化事件；一个 SDK 事件没有可见映射时继续读取下一条。
     */
    @Override
    public Optional<ModelResponseEvent> next(CancellationSignal cancellationSignal) {
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        if (closed) {
            return Optional.empty();
        }
        try {
            while (readyEvents.isEmpty()) {
                cancellationSignal.throwIfCancellationRequested();
                Optional<ResponseStreamEvent> sourceEvent;
                try (CancellationRegistration ignored =
                             cancellationSignal.onCancellation(this::close)) {
                    sourceEvent = cursor.next(cancellationSignal);
                }
                if (sourceEvent.isEmpty()) {
                    cancellationSignal.throwIfCancellationRequested();
                    return Optional.empty();
                }
                cancellationSignal.throwIfCancellationRequested();
                accept(sourceEvent.orElseThrow());
            }
            cancellationSignal.throwIfCancellationRequested();
            return Optional.of(readyEvents.remove());
        } catch (CancellationRequestedException cancellation) {
            throw cancellation;
        } catch (ModelException normalized) {
            throw normalized;
        } catch (RuntimeException failure) {
            // close() 唤醒阻塞读取时底层可能先抛 I/O 异常；取消裁决优先于传输重试。
            cancellationSignal.throwIfCancellationRequested();
            throw OpenAiErrorMapper.map(failure);
        }
    }

    /**
     * 关闭 SDK 流；该操作由 Runtime 的 try-with-resources 在完成、失败和取消路径统一调用。
     */
    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            try {
                cursor.close();
            } catch (RuntimeException closeFailure) {
                // sampling 已经由权威终态或主异常裁决；资源关闭失败不能反向覆盖结果。
                LOGGER.warn(
                        "infinity.agent.model.stream_close_failed",
                        logContext,
                        "protocol=OPENAI_RESPONSES errorType="
                                + closeFailure.getClass().getSimpleName()
                );
            }
        }
    }

    /**
     * 处理一个 SDK 事件，并把零到多条内部事件放入待拉取队列。
     */
    private void accept(ResponseStreamEvent event) {
        if (terminalReceived) {
            throw protocolFailure("Responses 终态后仍返回流事件");
        }
        accumulator.accumulate(event);
        event.outputItemAdded().ifPresent(this::registerOutputItem);
        event.outputTextDelta().ifPresent(this::enqueueTextDelta);
        event.functionCallArgumentsDelta().ifPresent(this::enqueueToolArgumentsDelta);
        event.outputItemDone().ifPresent(this::enqueueCompletedItem);

        if (event.isError()) {
            // 不透传供应商 error.message，避免正文或凭证进入上层异常日志。
            throw protocolFailure("Responses 流返回 error 事件");
        }
        if (event.isCompleted() || event.isFailed() || event.isIncomplete()) {
            enqueueTerminal();
            terminalReceived = true;
        }
    }

    /**
     * 从 output_item.added 获取 Function Call 的稳定关联身份。
     */
    private void registerOutputItem(ResponseOutputItemAddedEvent added) {
        registerToolIdentity(added.outputIndex(), added.item());
    }

    /**
     * 把 output_item.done 转换成权威完整输出项。
     */
    private void enqueueCompletedItem(ResponseOutputItemDoneEvent done) {
        registerToolIdentity(done.outputIndex(), done.item());
        List<ModelOutput> outputs = List.copyOf(outputMapper.apply(done.item()));
        CompletedItem completed = new CompletedItem(
                providerItemId(done.item(), done.outputIndex()),
                outputs
        );
        if (pendingCompletedItems.putIfAbsent(done.outputIndex(), completed) != null
                || done.outputIndex() < nextCompletedOutputIndex) {
            throw protocolFailure("Responses 重复返回 output_item.done");
        }
        flushCompletedItems();
    }

    /**
     * 按供应商 output_index 释放完整项，避免并行 Item 的完成先后改变 Transcript 顺序。
     */
    private void flushCompletedItems() {
        while (true) {
            CompletedItem completed = pendingCompletedItems.remove(nextCompletedOutputIndex);
            if (completed == null) {
                return;
            }
            completedOutputs.addAll(completed.outputs());
            if (!completed.outputs().isEmpty()) {
                readyEvents.add(new ModelOutputItemCompleted(
                        context,
                        nextSequence++,
                        nextCompletedOutputIndex,
                        completed.providerItemId(),
                        completed.outputs()
                ));
            }
            nextCompletedOutputIndex++;
        }
    }

    /**
     * 记录 Function Call 身份，并按原顺序释放此前暂存的参数片段。
     */
    private void registerToolIdentity(long outputIndex, ResponseOutputItem item) {
        if (!item.isFunctionCall()) {
            return;
        }
        ResponseFunctionToolCall functionCall = item.asFunctionCall();
        ToolIdentity identity = new ToolIdentity(functionCall.callId(), functionCall.name());
        ToolIdentity previous = toolIdentities.putIfAbsent(outputIndex, identity);
        if (previous != null && !previous.equals(identity)) {
            throw protocolFailure("Responses 同一输出序号出现冲突的工具身份");
        }
        List<String> pending = pendingArgumentDeltas.remove(outputIndex);
        if (pending != null) {
            for (String fragment : pending) {
                enqueueToolDelta(outputIndex, identity, fragment);
            }
        }
    }

    /**
     * 把最终可见文本 delta 加入瞬时事件队列。
     */
    private void enqueueTextDelta(ResponseTextDeltaEvent delta) {
        if (!delta.delta().isEmpty()) {
            readyEvents.add(new ModelTextDelta(
                    context,
                    nextSequence++,
                    delta.outputIndex(),
                    delta.contentIndex(),
                    delta.delta()
            ));
        }
    }

    /**
     * 按 output index 隔离 Function 参数 delta；身份未到齐时先暂存。
     */
    private void enqueueToolArgumentsDelta(ResponseFunctionCallArgumentsDeltaEvent delta) {
        if (delta.delta().isEmpty()) {
            return;
        }
        ToolIdentity identity = toolIdentities.get(delta.outputIndex());
        if (identity == null) {
            pendingArgumentDeltas
                    .computeIfAbsent(delta.outputIndex(), ignored -> new ArrayList<>())
                    .add(delta.delta());
            return;
        }
        enqueueToolDelta(delta.outputIndex(), identity, delta.delta());
    }

    /**
     * 加入已经能够稳定关联 Call ID 和工具名的参数增量。
     */
    private void enqueueToolDelta(long outputIndex, ToolIdentity identity, String fragment) {
        readyEvents.add(new ModelToolArgumentsDelta(
                context,
                nextSequence++,
                outputIndex,
                identity.callId(),
                identity.toolName(),
                fragment
        ));
    }

    /**
     * 校验最终 Response 与此前 item.done 聚合一致，并加入 sampling 终态。
     */
    private void enqueueTerminal() {
        if (!pendingArgumentDeltas.isEmpty()) {
            throw protocolFailure("Responses 工具参数缺少稳定调用标识");
        }
        if (!pendingCompletedItems.isEmpty()) {
            throw protocolFailure("Responses 完整输出项序号不连续");
        }
        Response response;
        try {
            response = accumulator.response();
        } catch (RuntimeException invalidResponse) {
            throw new ModelException(
                    ModelErrorKind.FATAL,
                    "Responses 流无法组装完整响应",
                    invalidResponse
            );
        }
        ModelStep terminal = terminalMapper.apply(response);
        boolean normalTerminal = terminal.stopReason() == ModelStopReason.FINAL
                || terminal.stopReason() == ModelStopReason.TOOL_CALLS;
        if (normalTerminal && !completedOutputs.equals(terminal.outputs())) {
            throw protocolFailure("Responses item.done 与最终响应输出不一致");
        }
        if (normalTerminal) {
            readyEvents.add(new ModelResponseCompleted(
                    context,
                    nextSequence++,
                    terminal.stopReason(),
                    terminal.usage()
            ));
        } else {
            readyEvents.add(new ModelResponseTerminated(
                    context,
                    nextSequence++,
                    terminal.stopReason(),
                    terminal.usage(),
                    terminal.outputs()
            ));
        }
    }

    /**
     * 为不同 Responses 输出项提取稳定供应商标识。
     */
    private static String providerItemId(ResponseOutputItem item, long outputIndex) {
        if (item.isMessage()) {
            return item.asMessage().id();
        }
        if (item.isReasoning()) {
            return item.asReasoning().id();
        }
        if (item.isFunctionCall()) {
            ResponseFunctionToolCall call = item.asFunctionCall();
            return call.id().orElse(call.callId());
        }
        return "responses:" + outputIndex;
    }

    /** 创建不携带供应商原始正文的协议错误。 */
    private static ModelException protocolFailure(String message) {
        return new ModelException(ModelErrorKind.FATAL, message);
    }

    /**
     * 保存一个 Function Call 已经确定的 Call ID 与工具名。
     *
     * @param callId 工具调用标识
     * @param toolName 工具名称
     */
    private record ToolIdentity(String callId, String toolName) {
        /** 校验工具身份字段均非空白。 */
        private ToolIdentity {
            callId = requireText(callId, "callId");
            toolName = requireText(toolName, "toolName");
        }

        /** 校验并返回非空白文本。 */
        private static String requireText(String value, String field) {
            Objects.requireNonNull(value, field + " 不能为空");
            if (value.isBlank()) {
                throw protocolFailure("Responses 工具身份字段为空：" + field);
            }
            return value;
        }
    }

    /**
     * 保存等待按 output_index 释放的完整供应商输出项。
     *
     * @param providerItemId 供应商稳定 Item 标识
     * @param outputs Provider 无关完整输出；空列表只用于推进无可见内容的 Item 序号
     */
    private record CompletedItem(String providerItemId, List<ModelOutput> outputs) {
        /** 复制输出集合，防止映射器返回的可变列表在排队期间发生变化。 */
        private CompletedItem {
            Objects.requireNonNull(providerItemId, "providerItemId 不能为空");
            outputs = List.copyOf(Objects.requireNonNull(outputs, "outputs 不能为空"));
        }
    }
}
