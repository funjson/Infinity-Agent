package dev.infinityagent.model.openai.gateway;

import com.openai.client.OpenAIClient;
import com.openai.models.ChatModel;
import com.openai.models.responses.EasyInputMessage;
import com.openai.models.responses.FunctionTool;
import com.openai.models.responses.Response;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseFunctionToolCall;
import com.openai.models.responses.ResponseIncludable;
import com.openai.models.responses.ResponseInputItem;
import com.openai.models.responses.ResponseOutputItem;
import com.openai.models.responses.ResponseReasoningItem;
import com.openai.models.responses.ResponseStatus;
import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.message.AssistantTextMessage;
import dev.infinityagent.model.message.AssistantToolCallMessage;
import dev.infinityagent.model.message.DeveloperModelMessage;
import dev.infinityagent.model.message.ModelMessage;
import dev.infinityagent.model.message.ProviderStateMessage;
import dev.infinityagent.model.message.ToolResultMessage;
import dev.infinityagent.model.message.UserModelMessage;
import dev.infinityagent.model.openai.client.OpenAiClientFactory;
import dev.infinityagent.model.openai.config.OpenAiProviderConfig;
import dev.infinityagent.model.openai.error.OpenAiErrorMapper;
import dev.infinityagent.model.openai.mapping.OpenAiJsonCodec;
import dev.infinityagent.model.openai.stream.ResponsesStreamAssembler;
import dev.infinityagent.model.output.ModelOutput;
import dev.infinityagent.model.output.ModelProviderStateOutput;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelTextOutput;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.protocol.ModelProtocol;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.request.ModelToolDefinition;
import dev.infinityagent.model.stream.ModelResponseStream;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 使用官方 OpenAI Java SDK 调用 Responses API。
 *
 * <p>该实现保留 Responses reasoning item 的有序不透明状态，与 Codex 对
 * {@code ResponseItem::Reasoning} 的保真历史语义一致。</p>
 */
public final class OpenAiResponsesModelGateway implements ModelGateway {
    private static final String REASONING_STATE = "responses.reasoning";

    private final OpenAiProviderConfig config;
    private final OpenAiClientFactory clientFactory;
    private final OpenAiJsonCodec jsonCodec;

    /**
     * 创建 Responses API 模型网关。
     *
     * @param config 供应商连接配置
     * @param clientFactory SDK 客户端工厂
     * @param jsonCodec JSON 转换器
     */
    public OpenAiResponsesModelGateway(
            OpenAiProviderConfig config,
            OpenAiClientFactory clientFactory,
            OpenAiJsonCodec jsonCodec
    ) {
        this.config = Objects.requireNonNull(config, "config 不能为空");
        if (config.protocol() != ModelProtocol.OPENAI_RESPONSES) {
            throw new IllegalArgumentException("Responses 网关只能使用 OPENAI_RESPONSES 协议");
        }
        this.clientFactory = Objects.requireNonNull(clientFactory, "clientFactory 不能为空");
        this.jsonCodec = Objects.requireNonNull(jsonCodec, "jsonCodec 不能为空");
    }

    /**
     * 调用 Responses API，并转换为 Runtime 标准输出。
     *
     * @param request Provider 无关模型请求
     * @param cancellationSignal 协作式取消信号
     * @return 标准模型步骤
     */
    @Override
    public ModelStep generate(ModelRequest request, CancellationSignal cancellationSignal) {
        Objects.requireNonNull(request, "request 不能为空");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        requireCompatibleRequest(request);
        cancellationSignal.throwIfCancellationRequested();
        try {
            OpenAIClient client = clientFactory.getOrCreate(config);
            Response response = client.responses().create(buildParams(request));
            cancellationSignal.throwIfCancellationRequested();
            return toModelStep(request, response);
        } catch (CancellationRequestedException cancellation) {
            // 取消属于 Runtime 控制流，不能映射成可重试传输错误。
            throw cancellation;
        } catch (ModelException normalized) {
            // 协议适配器已经分类的错误必须保留，避免再次映射丢失失败语义。
            throw normalized;
        } catch (RuntimeException failure) {
            throw OpenAiErrorMapper.map(failure);
        }
    }

    /**
     * 打开保留 Responses {@code output_item.done} 与 {@code response.completed} 边界的事件流。
     *
     * @param request Provider 无关模型请求
     * @param cancellationSignal 协作式取消信号
     * @return Runtime 主动拉取的类型化事件流
     */
    @Override
    public ModelResponseStream openStream(
            ModelRequest request,
            CancellationSignal cancellationSignal
    ) {
        Objects.requireNonNull(request, "request 不能为空");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        requireCompatibleRequest(request);
        cancellationSignal.throwIfCancellationRequested();
        if (!config.streaming()) {
            // 显式同步连接继续通过默认适配器生成相同的权威事件序列。
            return ModelGateway.super.openStream(request, cancellationSignal);
        }
        try {
            OpenAIClient client = clientFactory.getOrCreate(config);
            // 异步 SDK 在等待响应头期间已经暴露可关闭句柄，取消不必等到同步
            // createStreaming 返回。协议适配器再把回调局部转换为 Runtime pull 语义。
            var source = client.async().responses().createStreaming(buildParams(request));
            try {
                cancellationSignal.throwIfCancellationRequested();
                return new ResponsesStreamAssembler(
                        source,
                        request,
                        item -> toModelOutputs(request, item),
                        response -> toModelStep(request, response)
                );
            } catch (RuntimeException initializationFailure) {
                // 流已经建立但尚未交给 Runtime 时发生取消或初始化失败，必须立即释放连接。
                try {
                    source.close();
                } catch (RuntimeException ignoredCloseFailure) {
                    // 保留初始化或取消主异常，资源关闭失败不能覆盖原始控制流。
                }
                throw initializationFailure;
            }
        } catch (CancellationRequestedException cancellation) {
            throw cancellation;
        } catch (ModelException normalized) {
            throw normalized;
        } catch (RuntimeException failure) {
            throw OpenAiErrorMapper.map(failure);
        }
    }

    /**
     * 构建包含完整历史、模型能力和输出预算的 Responses 请求。
     */
    private ResponseCreateParams buildParams(ModelRequest request) {
        ResponseCreateParams.Builder builder = ResponseCreateParams.builder()
                .model(ChatModel.of(request.modelRef().modelId()))
                .instructions(request.baseInstructions())
                .input(ResponseCreateParams.Input.ofResponse(toInputItems(request.messages(), request)))
                .parallelToolCalls(request.modelInfo().capabilities().parallelToolCalls())
                .maxOutputTokens((long) request.maxOutputTokens());
        if (request.modelInfo().capabilities().reasoningStateReplay()) {
            // 与 Codex 请求 include=reasoning.encrypted_content 对齐，确保工具循环可回放推理状态。
            builder.addInclude(ResponseIncludable.REASONING_ENCRYPTED_CONTENT);
        }
        for (ModelToolDefinition tool : request.tools()) {
            builder.addTool(toFunctionTool(tool, request));
        }
        return builder.build();
    }

    /**
     * 转换 Function Tool，并从具体模型能力决定 strict。
     */
    private FunctionTool toFunctionTool(ModelToolDefinition tool, ModelRequest request) {
        return FunctionTool.builder()
                .name(tool.name())
                .description(tool.description())
                .parameters(jsonCodec.toResponsesParameters(tool.inputSchemaJson()))
                .strict(request.modelInfo().capabilities().strictToolSchema())
                .build();
    }

    /**
     * 按 Transcript 原始顺序转换模型历史。
     */
    private List<ResponseInputItem> toInputItems(List<ModelMessage> messages, ModelRequest request) {
        List<ResponseInputItem> inputs = new ArrayList<>(messages.size());
        for (ModelMessage message : messages) {
            if (message instanceof ProviderStateMessage providerState && !providerState.replayable()) {
                // 不可回放状态只用于审计，不能因为它存在就阻断后续正常模型请求。
                continue;
            }
            inputs.add(toInputItem(message, request));
        }
        return inputs;
    }

    /**
     * 转换一条模型消息，包括 Responses reasoning item 的原样回放。
     */
    private ResponseInputItem toInputItem(ModelMessage message, ModelRequest request) {
        if (message instanceof DeveloperModelMessage developer) {
            return textMessage(developer.content(), EasyInputMessage.Role.DEVELOPER);
        }
        if (message instanceof UserModelMessage user) {
            return textMessage(user.content(), EasyInputMessage.Role.USER);
        }
        if (message instanceof AssistantTextMessage assistant) {
            return textMessage(assistant.content(), EasyInputMessage.Role.ASSISTANT);
        }
        if (message instanceof AssistantToolCallMessage toolCall) {
            return ResponseInputItem.ofFunctionCall(ResponseFunctionToolCall.builder()
                    .callId(toolCall.callId())
                    .name(toolCall.toolName())
                    .arguments(toolCall.argumentsJson())
                    .build());
        }
        if (message instanceof ToolResultMessage toolResult) {
            return ResponseInputItem.ofFunctionCallOutput(ResponseInputItem.FunctionCallOutput.builder()
                    .callId(toolResult.callId())
                    .output(toolResult.output())
                    .build());
        }
        if (message instanceof ProviderStateMessage providerState) {
            if (!config.providerId().equals(providerState.providerId())
                    || providerState.protocol() != ModelProtocol.OPENAI_RESPONSES
                    || !REASONING_STATE.equals(providerState.stateType())) {
                throw new ModelException(ModelErrorKind.INVALID_REQUEST, "供应商状态与当前 Responses 请求不匹配");
            }
            if (!request.modelInfo().capabilities().reasoningStateReplay()) {
                throw new ModelException(ModelErrorKind.UNSUPPORTED_CAPABILITY, "当前模型未启用推理状态回放");
            }
            ResponseReasoningItem reasoning = jsonCodec.readSdkValue(
                    providerState.rawPayload(),
                    ResponseReasoningItem.class
            );
            return ResponseInputItem.ofReasoning(reasoning);
        }
        throw new IllegalArgumentException("不支持的 Responses 消息类型：" + message.getClass());
    }

    /**
     * 创建带指定角色的文本输入项。
     */
    private static ResponseInputItem textMessage(String content, EasyInputMessage.Role role) {
        return ResponseInputItem.ofEasyInputMessage(EasyInputMessage.builder()
                .content(content)
                .role(role)
                .build());
    }

    /**
     * 先判断响应终态，再决定是否允许工具调用进入 Runtime。
     */
    private ModelStep toModelStep(ModelRequest request, Response response) {
        ResponseStatus status = response.status().orElseThrow(
                () -> new ModelException(ModelErrorKind.FATAL, "Responses 响应缺少 status")
        );
        if (status.equals(ResponseStatus.FAILED)) {
            // 供应商失败响应仍可能带有已经完成的可审计输出。把停止原因交给 Runtime
            // 做原子失败收口；Function Call 无论参数看似完整与否都不进入该结果。
            return new ModelStep(
                    completedNonToolOutputs(request, response),
                    ModelStopReason.FAILED,
                    usage(response)
            );
        }
        if (status.equals(ResponseStatus.CANCELLED)
                || status.equals(ResponseStatus.IN_PROGRESS)
                || status.equals(ResponseStatus.QUEUED)) {
            throw new ModelException(ModelErrorKind.FATAL, "Responses 返回不可执行状态：" + status.asString());
        }
        if (containsRefusal(response)) {
            throw new ModelException(ModelErrorKind.FATAL, "模型拒绝当前请求");
        }
        if (status.equals(ResponseStatus.INCOMPLETE)) {
            Response.IncompleteDetails.Reason reason = response.incompleteDetails()
                    .flatMap(Response.IncompleteDetails::reason)
                    .orElseThrow(() -> new ModelException(
                            ModelErrorKind.FATAL,
                            "Responses incomplete 响应缺少 reason"
                    ));
            if (reason.equals(Response.IncompleteDetails.Reason.CONTENT_FILTER)) {
                // 内容策略终止不能伪装成可向用户展示的长度截断；与 Chat 的
                // content_filter 分支一致，在任何文本或工具进入 Runtime 前拒绝。
                throw new ModelException(ModelErrorKind.FATAL, "Responses 输出被内容策略截断");
            }
            if (!reason.equals(Response.IncompleteDetails.Reason.MAX_OUTPUT_TOKENS)) {
                throw new ModelException(
                        ModelErrorKind.FATAL,
                        "不支持的 Responses incomplete reason：" + reason.asString()
                );
            }
            // 只有 max_output_tokens 才属于输出预算耗尽。此时工具参数可能不完整，
            // 只保留文本和明确完成的推理状态供审计，禁止把 Function Call 交给 Runtime。
            return new ModelStep(
                    completedNonToolOutputs(request, response),
                    ModelStopReason.MAX_OUTPUT,
                    usage(response)
            );
        }
        if (!status.equals(ResponseStatus.COMPLETED)) {
            throw new ModelException(ModelErrorKind.FATAL, "未知 Responses 状态：" + status.asString());
        }

        List<ModelOutput> outputs = new ArrayList<>();
        int functionCalls = 0;
        for (ResponseOutputItem item : response.output()) {
            List<ModelOutput> mapped = toModelOutputs(request, item);
            outputs.addAll(mapped);
            if (mapped.stream().anyMatch(ModelToolCallOutput.class::isInstance)) {
                functionCalls++;
            }
        }
        return new ModelStep(
                outputs,
                functionCalls > 0 ? ModelStopReason.TOOL_CALLS : ModelStopReason.FINAL,
                usage(response)
        );
    }

    /**
     * 把单个完整 Responses 输出项映射为零到多个 Provider 无关输出。
     *
     * <p>Message 的多个 content part 仍属于同一个 item.done，因此一起返回；拒绝项交给
     * 最终 Response 状态校验；未启用的内置工具类型不能静默忽略。</p>
     */
    private List<ModelOutput> toModelOutputs(ModelRequest request, ResponseOutputItem item) {
        List<ModelOutput> outputs = new ArrayList<>();
        if (item.isReasoning()) {
            boolean replayable = request.modelInfo().capabilities().reasoningStateReplay();
            outputs.add(new ModelProviderStateOutput(
                    config.providerId(),
                    ModelProtocol.OPENAI_RESPONSES,
                    REASONING_STATE,
                    jsonCodec.writeJsonValue(item._json().orElseThrow(
                            () -> new ModelException(
                                    ModelErrorKind.FATAL,
                                    "reasoning item 缺少原始 JSON"
                            )
                    )),
                    replayable
            ));
        } else if (item.isMessage()) {
            item.asMessage().content().stream()
                    .flatMap(content -> content.outputText().stream())
                    .map(outputText -> new ModelTextOutput(outputText.text()))
                    .forEach(outputs::add);
        } else if (item.isFunctionCall()) {
            ResponseFunctionToolCall toolCall = item.asFunctionCall();
            outputs.add(new ModelToolCallOutput(
                    toolCall.callId(),
                    toolCall.name(),
                    toolCall.arguments()
            ));
        } else {
            throw new ModelException(
                    ModelErrorKind.UNSUPPORTED_CAPABILITY,
                    "当前 Runtime 不支持 Responses 输出项类型"
            );
        }
        return List.copyOf(outputs);
    }

    /**
     * 判断输出中是否包含拒绝项。
     */
    private static boolean containsRefusal(Response response) {
        return response.output().stream()
                .filter(ResponseOutputItem::isMessage)
                .flatMap(item -> item.asMessage().content().stream())
                .anyMatch(content -> content.isRefusal());
    }

    /**
     * 提取已完成文本，不携带截断工具参数或推理状态。
     */
    private List<ModelOutput> completedNonToolOutputs(ModelRequest request, Response response) {
        List<ModelOutput> outputs = new ArrayList<>();
        for (ResponseOutputItem item : response.output()) {
            if (item.isMessage()) {
                item.asMessage().content().stream()
                        .flatMap(content -> content.outputText().stream())
                        .map(outputText -> new ModelTextOutput(outputText.text()))
                        .forEach(outputs::add);
            } else if (item.isReasoning()
                    && item.asReasoning().status()
                            .filter(com.openai.models.responses.ResponseReasoningItem.Status.COMPLETED::equals)
                            .isPresent()) {
                // 只有供应商明确标记完成的推理 Item 才可回放；不完整状态可能缺字段，
                // 保存它会让下一次请求携带无法验证的 Provider 私有片段。
                boolean replayable = request.modelInfo().capabilities().reasoningStateReplay();
                outputs.add(new ModelProviderStateOutput(
                        config.providerId(),
                        ModelProtocol.OPENAI_RESPONSES,
                        REASONING_STATE,
                        jsonCodec.writeJsonValue(item._json().orElseThrow(
                                () -> new ModelException(
                                        ModelErrorKind.FATAL,
                                        "已完成 reasoning item 缺少原始 JSON"
                                )
                        )),
                        replayable
                ));
            }
        }
        return List.copyOf(outputs);
    }

    /**
     * 提取 Responses Token 用量。
     */
    private static ModelUsage usage(Response response) {
        return response.usage()
                .map(value -> new ModelUsage(value.inputTokens(), value.outputTokens()))
                .orElseGet(ModelUsage::unknown);
    }

    /**
     * 校验请求归属、线协议以及模型工具能力。
     */
    private void requireCompatibleRequest(ModelRequest request) {
        if (!config.providerId().equals(request.modelRef().providerId())) {
            throw new IllegalArgumentException("模型请求供应商与 Responses 网关不匹配：" + request.modelRef().providerId());
        }
        if (request.modelInfo().protocol() != ModelProtocol.OPENAI_RESPONSES) {
            throw new IllegalArgumentException("ModelInfo 线协议与 Responses 网关不匹配");
        }
        if (!request.tools().isEmpty() && !request.modelInfo().capabilities().functionTools()) {
            throw new ModelException(ModelErrorKind.UNSUPPORTED_CAPABILITY, "当前模型不支持函数工具调用");
        }
    }
}
