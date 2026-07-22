package dev.infinityagent.model.openai.stream;

import com.openai.core.JsonValue;
import com.openai.core.http.AsyncStreamResponse;
import com.openai.helpers.ChatCompletionAccumulator;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionChunk;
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
import java.util.function.BiFunction;

/**
 * 把 Chat Completions Chunk 流转换为 Runtime 主动拉取的类型化模型事件。
 *
 * <p>Chat 兼容协议没有 Codex Responses 的 {@code output_item.done}。因此文本和参数 delta
 * 只供观察；完整消费流、确认 finish reason 并由 SDK 组装成功后，才按固定规范顺序合成
 * {@link ModelOutputItemCompleted}。这是 Infinity 多供应商工程适配。</p>
 */
public final class ChatCompletionStreamAssembler implements ModelResponseStream {
    private static final String REASONING_CONTENT = "reasoning_content";
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(
            ChatCompletionStreamAssembler.class
    );

    private final AsyncSdkEventCursor<ChatCompletionChunk> cursor;
    private final ChatCompletionAccumulator accumulator = ChatCompletionAccumulator.create();
    private final ModelStreamContext context;
    private final AgentLogContext logContext;
    private final BiFunction<ChatCompletion, String, ModelStep> terminalMapper;
    private final Queue<ModelResponseEvent> readyEvents = new ArrayDeque<>();
    private final StringBuilder reasoningContent = new StringBuilder();
    private final Map<Long, ToolIdentity> toolIdentities = new HashMap<>();
    private final Map<Long, List<String>> pendingArgumentDeltas = new HashMap<>();

    private long nextSequence;
    private boolean finishReasonReceived;
    private boolean finalized;
    private volatile boolean closed;

    /**
     * 创建 Chat Completions 事件流适配器。
     *
     * @param source SDK 流式响应
     * @param request 当前模型请求
     * @param terminalMapper 完整 Chat 响应和推理扩展的最终映射器
     */
    public ChatCompletionStreamAssembler(
            AsyncStreamResponse<ChatCompletionChunk> source,
            ModelRequest request,
            BiFunction<ChatCompletion, String, ModelStep> terminalMapper
    ) {
        this.cursor = new AsyncSdkEventCursor<>(
                Objects.requireNonNull(source, "source 不能为空")
        );
        this.context = ModelStreamContext.from(Objects.requireNonNull(request, "request 不能为空"));
        this.logContext = AgentLogContext
                .task(request.threadId(), request.turnId(), request.taskId())
                .withStep(request.stepId());
        this.terminalMapper = Objects.requireNonNull(terminalMapper, "terminalMapper 不能为空");
    }

    /**
     * 拉取下一条归一化事件；Usage-only Chunk 会被完整消费但不会产生展示事件。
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
                Optional<ChatCompletionChunk> sourceChunk;
                try (CancellationRegistration ignored =
                             cancellationSignal.onCancellation(this::close)) {
                    sourceChunk = cursor.next(cancellationSignal);
                }
                cancellationSignal.throwIfCancellationRequested();
                if (sourceChunk.isEmpty()) {
                    if (!finalized) {
                        finalizeResponse();
                    }
                    if (readyEvents.isEmpty()) {
                        return Optional.empty();
                    }
                    break;
                }
                cancellationSignal.throwIfCancellationRequested();
                accept(sourceChunk.orElseThrow());
            }
            cancellationSignal.throwIfCancellationRequested();
            return Optional.of(readyEvents.remove());
        } catch (CancellationRequestedException cancellation) {
            throw cancellation;
        } catch (ModelException normalized) {
            throw normalized;
        } catch (RuntimeException failure) {
            // 取消回调关闭连接后可能先看到 I/O 异常；必须恢复为 Runtime 取消控制流。
            cancellationSignal.throwIfCancellationRequested();
            throw OpenAiErrorMapper.map(failure);
        }
    }

    /**
     * 关闭 SDK 流；完成、失败和取消路径都由 Runtime 统一调用。
     */
    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            try {
                cursor.close();
            } catch (RuntimeException closeFailure) {
                // close 是资源回收，不允许覆盖已经形成的 sampling 终态或取消控制流。
                LOGGER.warn(
                        "infinity.agent.model.stream_close_failed",
                        logContext,
                        "protocol=OPENAI_CHAT_COMPLETIONS errorType="
                                + closeFailure.getClass().getSimpleName()
                );
            }
        }
    }

    /**
     * 累积一个 Chunk，并发布能够稳定关联的瞬时增量。
     */
    private void accept(ChatCompletionChunk chunk) {
        accumulator.accumulate(chunk);
        for (ChatCompletionChunk.Choice choice : chunk.choices()) {
            if (choice.index() != 0) {
                throw protocolFailure("Chat 流返回了未请求的多 choice 输出");
            }
            ChatCompletionChunk.Choice.Delta delta = choice.delta();
            if (finishReasonReceived && containsBusinessDelta(delta)) {
                throw protocolFailure("Chat finish reason 后仍返回业务增量");
            }
            appendReasoningDelta(delta);
            enqueueTextDelta(delta);
            enqueueToolDeltas(delta);
            if (choice.finishReason().isPresent()) {
                if (finishReasonReceived) {
                    throw protocolFailure("Chat 流重复返回 finish reason");
                }
                finishReasonReceived = true;
            }
        }
    }

    /**
     * 在物理流结束时校验 finish reason，并合成权威完成项与 sampling 终态。
     */
    private void finalizeResponse() {
        if (!finishReasonReceived) {
            throw new ModelException(
                    ModelErrorKind.RETRYABLE_TRANSPORT,
                    "Chat 流在 finish reason 前结束"
            );
        }
        if (!pendingArgumentDeltas.isEmpty()) {
            throw protocolFailure("Chat 工具参数缺少稳定调用标识");
        }
        ChatCompletion completion;
        try {
            completion = accumulator.chatCompletion();
        } catch (RuntimeException invalidCompletion) {
            throw new ModelException(
                    ModelErrorKind.FATAL,
                    "Chat 流无法组装完整响应",
                    invalidCompletion
            );
        }
        ModelStep terminal = terminalMapper.apply(completion, reasoningContent.toString());
        for (int outputIndex = 0; outputIndex < terminal.outputs().size(); outputIndex++) {
            ModelOutput output = terminal.outputs().get(outputIndex);
            readyEvents.add(new ModelOutputItemCompleted(
                    context,
                    nextSequence++,
                    outputIndex,
                    "chat:" + completion.id() + ":" + outputIndex,
                    List.of(output)
            ));
        }
        if (terminal.stopReason() == ModelStopReason.FINAL
                || terminal.stopReason() == ModelStopReason.TOOL_CALLS) {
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
        finalized = true;
    }

    /**
     * 拼接兼容供应商扩展的 reasoning_content 字符串。
     */
    private void appendReasoningDelta(ChatCompletionChunk.Choice.Delta delta) {
        JsonValue value = delta._additionalProperties().get(REASONING_CONTENT);
        if (value == null) {
            return;
        }
        try {
            String fragment = value.convert(String.class);
            if (fragment != null) {
                reasoningContent.append(fragment);
            }
        } catch (RuntimeException invalidReasoning) {
            throw new ModelException(
                    ModelErrorKind.FATAL,
                    "Chat reasoning_content 不是字符串",
                    invalidReasoning
            );
        }
    }

    /**
     * 发布 Chat 文本增量；单 choice 和单 content 字段均使用索引零。
     */
    private void enqueueTextDelta(ChatCompletionChunk.Choice.Delta delta) {
        delta.content()
                .filter(fragment -> !fragment.isEmpty())
                .ifPresent(fragment -> readyEvents.add(new ModelTextDelta(
                        context,
                        nextSequence++,
                        0,
                        0,
                        fragment
                )));
    }

    /**
     * 按 tool_call.index 隔离并发布 Function 参数增量。
     */
    private void enqueueToolDeltas(ChatCompletionChunk.Choice.Delta delta) {
        for (ChatCompletionChunk.Choice.Delta.ToolCall toolCall
                : delta.toolCalls().orElse(List.of())) {
            long toolIndex = toolCall.index();
            ToolIdentity identity = toolIdentities.computeIfAbsent(
                    toolIndex,
                    ignored -> new ToolIdentity()
            );
            toolCall.id().filter(value -> !value.isBlank()).ifPresent(identity::acceptCallId);
            toolCall.function().ifPresent(function -> {
                function.name().filter(value -> !value.isBlank()).ifPresent(identity::acceptToolName);
                flushPending(toolIndex, identity);
                function.arguments().filter(value -> !value.isEmpty()).ifPresent(arguments -> {
                    if (identity.complete()) {
                        enqueueToolDelta(toolIndex, identity, arguments);
                    } else {
                        pendingArgumentDeltas
                                .computeIfAbsent(toolIndex, ignored -> new ArrayList<>())
                                .add(arguments);
                    }
                });
            });
            flushPending(toolIndex, identity);
        }
    }

    /**
     * 在工具身份完整后按原片段顺序释放暂存参数。
     */
    private void flushPending(long toolIndex, ToolIdentity identity) {
        if (!identity.complete()) {
            return;
        }
        List<String> pending = pendingArgumentDeltas.remove(toolIndex);
        if (pending != null) {
            for (String fragment : pending) {
                enqueueToolDelta(toolIndex, identity, fragment);
            }
        }
    }

    /**
     * 加入已经具备稳定工具身份的参数增量。
     */
    private void enqueueToolDelta(long toolIndex, ToolIdentity identity, String fragment) {
        readyEvents.add(new ModelToolArgumentsDelta(
                context,
                nextSequence++,
                toolIndex,
                identity.callId(),
                identity.toolName(),
                fragment
        ));
    }

    /**
     * 判断 finish reason 之后的 Chunk 是否仍携带模型业务正文。
     */
    private static boolean containsBusinessDelta(ChatCompletionChunk.Choice.Delta delta) {
        return delta.content().filter(value -> !value.isEmpty()).isPresent()
                || delta.refusal().filter(value -> !value.isEmpty()).isPresent()
                || delta.toolCalls().filter(value -> !value.isEmpty()).isPresent()
                || delta._additionalProperties().containsKey(REASONING_CONTENT);
    }

    /** 创建不携带供应商原始正文的协议错误。 */
    private static ModelException protocolFailure(String message) {
        return new ModelException(ModelErrorKind.FATAL, message);
    }

    /** 保存一个 Chat Function Call 跨多个 Chunk 逐步到达的稳定身份。 */
    private static final class ToolIdentity {
        private String callId;
        private String toolName;

        /** 接收且校验 Call ID。 */
        private void acceptCallId(String value) {
            if (callId != null && !callId.equals(value)) {
                throw protocolFailure("Chat 同一工具序号出现冲突的 Call ID");
            }
            callId = value;
        }

        /** 接收且校验工具名。 */
        private void acceptToolName(String value) {
            if (toolName != null && !toolName.equals(value)) {
                throw protocolFailure("Chat 同一工具序号出现冲突的工具名");
            }
            toolName = value;
        }

        /** 判断稳定身份是否完整。 */
        private boolean complete() {
            return callId != null && toolName != null;
        }

        /** 返回已经完成的 Call ID。 */
        private String callId() {
            return Objects.requireNonNull(callId, "callId 尚未完成");
        }

        /** 返回已经完成的工具名。 */
        private String toolName() {
            return Objects.requireNonNull(toolName, "toolName 尚未完成");
        }
    }
}
