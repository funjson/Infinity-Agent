package dev.infinityagent.model.openai.gateway;

import com.openai.client.OpenAIClient;
import com.openai.core.JsonValue;
import com.openai.models.ChatModel;
import com.openai.models.FunctionDefinition;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionAssistantMessageParam;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionFunctionTool;
import com.openai.models.chat.completions.ChatCompletionMessage;
import com.openai.models.chat.completions.ChatCompletionMessageFunctionToolCall;
import com.openai.models.chat.completions.ChatCompletionMessageToolCall;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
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
import dev.infinityagent.model.openai.config.ChatInstructionRole;
import dev.infinityagent.model.openai.config.ChatTokenLimitField;
import dev.infinityagent.model.openai.config.ChatWireProfile;
import dev.infinityagent.model.openai.config.OpenAiProviderConfig;
import dev.infinityagent.model.openai.error.OpenAiErrorMapper;
import dev.infinityagent.model.openai.mapping.OpenAiJsonCodec;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 使用官方 OpenAI Java SDK 调用 Chat Completions 兼容接口。
 *
 * <p>该适配器是 Infinity 多供应商工程适配。所有线协议差异来自显式
 * {@link ChatWireProfile}，不得根据供应商名称加入隐式分支。</p>
 */
public final class OpenAiChatCompletionsModelGateway implements ModelGateway {
    private static final String REASONING_CONTENT = "reasoning_content";

    private final OpenAiProviderConfig config;
    private final ChatWireProfile wireProfile;
    private final OpenAiClientFactory clientFactory;
    private final OpenAiJsonCodec jsonCodec;

    /**
     * 创建 Chat Completions 兼容模型网关。
     *
     * @param config 供应商连接配置
     * @param wireProfile 供应商公开声明的线协议差异
     * @param clientFactory SDK 客户端工厂
     * @param jsonCodec JSON 转换器
     */
    public OpenAiChatCompletionsModelGateway(
            OpenAiProviderConfig config,
            ChatWireProfile wireProfile,
            OpenAiClientFactory clientFactory,
            OpenAiJsonCodec jsonCodec
    ) {
        this.config = Objects.requireNonNull(config, "config 不能为空");
        if (config.protocol() != ModelProtocol.OPENAI_CHAT_COMPLETIONS) {
            throw new IllegalArgumentException("Chat Completions 网关只能使用 OPENAI_CHAT_COMPLETIONS 协议");
        }
        this.wireProfile = Objects.requireNonNull(wireProfile, "wireProfile 不能为空");
        this.clientFactory = Objects.requireNonNull(clientFactory, "clientFactory 不能为空");
        this.jsonCodec = Objects.requireNonNull(jsonCodec, "jsonCodec 不能为空");
    }

    /**
     * 调用兼容端点，并把响应转换为 Runtime 标准输出。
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
            ChatCompletion completion = client.chat().completions().create(buildParams(request));
            cancellationSignal.throwIfCancellationRequested();
            return toModelStep(request, completion);
        } catch (CancellationRequestedException cancellation) {
            // 取消属于 Runtime 控制流，不能映射成可重试传输错误。
            throw cancellation;
        } catch (ModelException normalized) {
            // 协议适配器已经分类的错误必须原样传播给 Runtime。
            throw normalized;
        } catch (RuntimeException failure) {
            throw OpenAiErrorMapper.map(failure);
        }
    }

    /**
     * 按线协议配置构建请求；兼容默认不会发送可选扩展参数。
     */
    private ChatCompletionCreateParams buildParams(ModelRequest request) {
        ChatCompletionCreateParams.Builder builder = ChatCompletionCreateParams.builder()
                .model(ChatModel.of(request.modelRef().modelId()));
        if (wireProfile.tokenLimitField() == ChatTokenLimitField.MAX_TOKENS) {
            builder.maxTokens((long) request.maxOutputTokens());
        } else {
            builder.maxCompletionTokens((long) request.maxOutputTokens());
        }
        if (wireProfile.parallelToolCallsParameter()) {
            builder.parallelToolCalls(request.modelInfo().capabilities().parallelToolCalls());
        }
        appendBaseInstructions(builder, request.baseInstructions());
        appendMessages(builder, request.messages(), request);
        for (ModelToolDefinition tool : request.tools()) {
            builder.addTool(toFunctionTool(tool, request));
        }
        return builder.build();
    }

    /**
     * 按当前兼容端点已经声明的约束角色追加可信基础指令。
     *
     * <p>该消息必须位于 Transcript 历史之前，并且不能降级为普通用户消息。不同兼容
     * 服务是否接受 {@code developer} 角色由 {@link ChatWireProfile} 显式决定。</p>
     */
    private void appendBaseInstructions(
            ChatCompletionCreateParams.Builder builder,
            String baseInstructions
    ) {
        if (wireProfile.instructionRole() == ChatInstructionRole.SYSTEM) {
            builder.addSystemMessage(baseInstructions);
        } else {
            builder.addDeveloperMessage(baseInstructions);
        }
    }

    /**
     * 按历史顺序追加消息，并把同一次模型响应的文本、推理状态和工具调用合成一个 assistant 对象。
     */
    private void appendMessages(
            ChatCompletionCreateParams.Builder builder,
            List<ModelMessage> messages,
            ModelRequest request
    ) {
        int index = 0;
        while (index < messages.size()) {
            ModelMessage message = messages.get(index);
            if (message instanceof DeveloperModelMessage developer) {
                if (wireProfile.instructionRole() == ChatInstructionRole.SYSTEM) {
                    builder.addSystemMessage(developer.content());
                } else {
                    builder.addDeveloperMessage(developer.content());
                }
                index++;
            } else if (message instanceof UserModelMessage user) {
                builder.addUserMessage(user.content());
                index++;
            } else if (message instanceof ProviderStateMessage providerState && !providerState.replayable()) {
                // 审计型状态不进入线协议，也不能生成一条空 assistant 消息。
                index++;
            } else if (isAssistantPart(message)) {
                ChatCompletionAssistantMessageParam.Builder assistant =
                        ChatCompletionAssistantMessageParam.builder();
                StringBuilder content = new StringBuilder();
                while (index < messages.size() && isAssistantPart(messages.get(index))) {
                    ModelMessage part = messages.get(index++);
                    if (part instanceof AssistantTextMessage text) {
                        content.append(text.content());
                    } else if (part instanceof AssistantToolCallMessage toolCall) {
                        assistant.addToolCall(toAssistantToolCall(toolCall));
                    } else if (part instanceof ProviderStateMessage providerState) {
                        appendReasoningState(assistant, providerState, request);
                    }
                }
                if (!content.isEmpty()) {
                    assistant.content(content.toString());
                }
                builder.addMessage(assistant.build());
            } else if (message instanceof ToolResultMessage toolResult) {
                builder.addMessage(
                        ChatCompletionToolMessageParam.builder()
                                .toolCallId(toolResult.callId())
                                .content(toolResult.output())
                                .build()
                );
                index++;
            } else {
                throw new IllegalArgumentException("不支持的 Chat Completions 消息类型：" + message.getClass());
            }
        }
    }

    /**
     * 判断消息是否属于同一个 Chat assistant 复合对象。
     */
    private static boolean isAssistantPart(ModelMessage message) {
        return message instanceof AssistantTextMessage
                || message instanceof AssistantToolCallMessage
                || message instanceof ProviderStateMessage;
    }

    /**
     * 回放供应商要求保留的 reasoning_content；归属或能力不匹配时必须拒绝而不是静默串用。
     */
    private void appendReasoningState(
            ChatCompletionAssistantMessageParam.Builder assistant,
            ProviderStateMessage state,
            ModelRequest request
    ) {
        if (!state.replayable()) {
            return;
        }
        if (!config.providerId().equals(state.providerId())
                || state.protocol() != ModelProtocol.OPENAI_CHAT_COMPLETIONS
                || !REASONING_CONTENT.equals(state.stateType())) {
            throw new ModelException(ModelErrorKind.INVALID_REQUEST, "供应商推理状态与当前 Chat 请求不匹配");
        }
        if (!wireProfile.reasoningContentReplay()
                || !request.modelInfo().capabilities().reasoningStateReplay()) {
            throw new ModelException(ModelErrorKind.UNSUPPORTED_CAPABILITY, "当前模型未启用推理状态回放");
        }
        assistant.putAdditionalProperty(REASONING_CONTENT, jsonCodec.readJsonValue(state.rawPayload()));
    }

    /**
     * 转换工具调用历史。
     */
    private static ChatCompletionMessageFunctionToolCall toAssistantToolCall(
            AssistantToolCallMessage toolCall
    ) {
        return ChatCompletionMessageFunctionToolCall.builder()
                .id(toolCall.callId())
                .function(ChatCompletionMessageFunctionToolCall.Function.builder()
                        .name(toolCall.toolName())
                        .arguments(toolCall.argumentsJson())
                        .build())
                .build();
    }

    /**
     * 转换工具定义，并仅在模型和线协议都明确支持时发送 strict。
     */
    private ChatCompletionFunctionTool toFunctionTool(ModelToolDefinition tool, ModelRequest request) {
        FunctionDefinition.Builder function = FunctionDefinition.builder()
                .name(tool.name())
                .description(tool.description())
                .parameters(jsonCodec.toChatParameters(tool.inputSchemaJson()));
        if (wireProfile.strictToolSchemaParameter()) {
            function.strict(request.modelInfo().capabilities().strictToolSchema());
        }
        return ChatCompletionFunctionTool.builder().function(function.build()).build();
    }

    /**
     * 先判断终止原因，再决定哪些输出允许进入工具调度。
     */
    private ModelStep toModelStep(ModelRequest request, ChatCompletion completion) {
        if (completion.choices().isEmpty()) {
            throw new ModelException(ModelErrorKind.FATAL, "Chat Completions 未返回 choice");
        }
        ChatCompletion.Choice choice = completion.choices().getFirst();
        ChatCompletionMessage message = choice.message();
        if (message.refusal().filter(value -> !value.isBlank()).isPresent()) {
            throw new ModelException(ModelErrorKind.FATAL, "模型拒绝当前请求");
        }
        if (choice.finishReason().equals(ChatCompletion.Choice.FinishReason.CONTENT_FILTER)) {
            throw new ModelException(ModelErrorKind.FATAL, "模型输出被内容策略截断");
        }
        if (choice.finishReason().equals(ChatCompletion.Choice.FinishReason.LENGTH)) {
            List<ModelOutput> completedOutputs = new ArrayList<>();
            // Chat 兼容供应商没有标准化的 Item 完成状态。reasoning_content 与文本均按
            // 已返回片段保留；Tool Call 参数可能被长度限制截断，因此一律不加入输出。
            appendReasoningOutput(request, message, completedOutputs);
            message.content()
                    .filter(value -> !value.isBlank())
                    .map(ModelTextOutput::new)
                    .ifPresent(completedOutputs::add);
            return new ModelStep(
                    completedOutputs,
                    ModelStopReason.MAX_OUTPUT,
                    usage(completion)
            );
        }
        if (!choice.finishReason().equals(ChatCompletion.Choice.FinishReason.STOP)
                && !choice.finishReason().equals(ChatCompletion.Choice.FinishReason.TOOL_CALLS)) {
            throw new ModelException(ModelErrorKind.FATAL, "不支持的 Chat finish_reason："
                    + choice.finishReason().asString());
        }

        List<ModelOutput> outputs = new ArrayList<>();
        appendReasoningOutput(request, message, outputs);
        message.content().filter(value -> !value.isBlank()).ifPresent(value -> outputs.add(new ModelTextOutput(value)));
        int functionCalls = 0;
        for (ChatCompletionMessageToolCall toolCall : message.toolCalls().orElse(List.of())) {
            if (!toolCall.isFunction()) {
                throw new ModelException(ModelErrorKind.UNSUPPORTED_CAPABILITY, "不支持非 Function 工具调用");
            }
            ChatCompletionMessageFunctionToolCall functionCall = toolCall.asFunction();
            outputs.add(new ModelToolCallOutput(
                    functionCall.id(),
                    functionCall.function().name(),
                    functionCall.function().arguments()
            ));
            functionCalls++;
        }

        if (choice.finishReason().equals(ChatCompletion.Choice.FinishReason.TOOL_CALLS)) {
            if (functionCalls == 0) {
                throw new ModelException(ModelErrorKind.FATAL, "finish_reason=tool_calls 但响应没有 Function 调用");
            }
            return new ModelStep(outputs, ModelStopReason.TOOL_CALLS, usage(completion));
        }
        if (functionCalls > 0) {
            throw new ModelException(ModelErrorKind.FATAL, "finish_reason=stop 时响应仍包含工具调用");
        }
        return new ModelStep(outputs, ModelStopReason.FINAL, usage(completion));
    }

    /**
     * 把 reasoning_content 作为有序不透明状态写入统一输出。
     */
    private void appendReasoningOutput(
            ModelRequest request,
            ChatCompletionMessage message,
            List<ModelOutput> outputs
    ) {
        JsonValue reasoning = message._additionalProperties().get(REASONING_CONTENT);
        if (reasoning == null) {
            return;
        }
        boolean replayable = wireProfile.reasoningContentReplay()
                && request.modelInfo().capabilities().reasoningStateReplay();
        outputs.add(new ModelProviderStateOutput(
                config.providerId(),
                ModelProtocol.OPENAI_CHAT_COMPLETIONS,
                REASONING_CONTENT,
                jsonCodec.writeJsonValue(reasoning),
                replayable
        ));
    }

    /**
     * 提取 Token 用量；供应商未返回时使用未知值。
     */
    private static ModelUsage usage(ChatCompletion completion) {
        return completion.usage()
                .map(value -> new ModelUsage(value.promptTokens(), value.completionTokens()))
                .orElseGet(ModelUsage::unknown);
    }

    /**
     * 校验请求归属、线协议以及模型工具能力。
     */
    private void requireCompatibleRequest(ModelRequest request) {
        if (!config.providerId().equals(request.modelRef().providerId())) {
            throw new IllegalArgumentException("模型请求供应商与 Chat 网关不匹配：" + request.modelRef().providerId());
        }
        if (request.modelInfo().protocol() != ModelProtocol.OPENAI_CHAT_COMPLETIONS) {
            throw new IllegalArgumentException("ModelInfo 线协议与 Chat 网关不匹配");
        }
        if (!request.tools().isEmpty() && !request.modelInfo().capabilities().functionTools()) {
            throw new ModelException(ModelErrorKind.UNSUPPORTED_CAPABILITY, "当前模型不支持函数工具调用");
        }
    }
}
