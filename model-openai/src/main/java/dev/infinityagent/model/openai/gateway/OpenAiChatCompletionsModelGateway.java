package dev.infinityagent.model.openai.gateway;

import com.openai.client.OpenAIClient;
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
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.message.AssistantTextMessage;
import dev.infinityagent.model.message.AssistantToolCallMessage;
import dev.infinityagent.model.message.DeveloperModelMessage;
import dev.infinityagent.model.message.ModelMessage;
import dev.infinityagent.model.message.ToolResultMessage;
import dev.infinityagent.model.message.UserModelMessage;
import dev.infinityagent.model.openai.client.OpenAiClientFactory;
import dev.infinityagent.model.openai.config.OpenAiProviderConfig;
import dev.infinityagent.model.openai.error.OpenAiErrorMapper;
import dev.infinityagent.model.openai.mapping.OpenAiJsonCodec;
import dev.infinityagent.model.output.ModelOutput;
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
 * <p>DeepSeek、GLM、Kimi 以及多数开源推理服务当前主要兼容该协议，而不是 Responses API。</p>
 */
public final class OpenAiChatCompletionsModelGateway implements ModelGateway {
    private final OpenAiProviderConfig config;
    private final OpenAiClientFactory clientFactory;
    private final OpenAiJsonCodec jsonCodec;

    /**
     * 创建 Chat Completions 兼容模型网关。
     *
     * @param config 供应商配置
     * @param clientFactory SDK 客户端工厂
     * @param jsonCodec 工具参数结构转换器
     */
    public OpenAiChatCompletionsModelGateway(
            OpenAiProviderConfig config,
            OpenAiClientFactory clientFactory,
            OpenAiJsonCodec jsonCodec
    ) {
        this.config = Objects.requireNonNull(config, "config 不能为空");
        if (config.protocol() != ModelProtocol.OPENAI_CHAT_COMPLETIONS) {
            throw new IllegalArgumentException(
                    "Chat Completions 网关只能使用 OPENAI_CHAT_COMPLETIONS 协议"
            );
        }
        this.clientFactory = Objects.requireNonNull(clientFactory, "clientFactory 不能为空");
        this.jsonCodec = Objects.requireNonNull(jsonCodec, "jsonCodec 不能为空");
    }

    /**
     * 把 Runtime 模型请求转换为 Chat Completions 调用，并标准化文本和工具调用。
     *
     * @param request Provider 无关模型请求
     * @param cancellationSignal 协作式取消信号
     * @return 标准化模型步骤
     */
    @Override
    public ModelStep generate(ModelRequest request, CancellationSignal cancellationSignal) {
        Objects.requireNonNull(request, "request 不能为空");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        requireProvider(request);
        cancellationSignal.throwIfCancellationRequested();

        try {
            OpenAIClient client = clientFactory.getOrCreate(config);
            ChatCompletion completion = client.chat().completions().create(buildParams(request));
            cancellationSignal.throwIfCancellationRequested();
            return toModelStep(completion);
        } catch (RuntimeException failure) {
            throw OpenAiErrorMapper.map(failure);
        }
    }

    /**
     * 构建包含会话历史、工具目录和输出预算的 Chat Completions 请求。
     */
    private ChatCompletionCreateParams buildParams(ModelRequest request) {
        ChatCompletionCreateParams.Builder builder = ChatCompletionCreateParams.builder()
                .model(ChatModel.of(request.modelRef().modelId()))
                .maxCompletionTokens((long) request.maxOutputTokens())
                .parallelToolCalls(request.parallelToolCalls());
        appendMessages(builder, request.messages());
        for (ModelToolDefinition tool : request.tools()) {
            builder.addTool(toFunctionTool(tool));
        }
        return builder.build();
    }

    /**
     * 按历史顺序追加消息，并把相邻助手工具调用合并为一个助手消息。
     */
    private void appendMessages(
            ChatCompletionCreateParams.Builder builder,
            List<ModelMessage> messages
    ) {
        int index = 0;
        while (index < messages.size()) {
            ModelMessage message = messages.get(index);
            if (message instanceof DeveloperModelMessage developer) {
                builder.addDeveloperMessage(developer.content());
                index++;
            } else if (message instanceof UserModelMessage user) {
                builder.addUserMessage(user.content());
                index++;
            } else if (message instanceof AssistantTextMessage assistant) {
                builder.addAssistantMessage(assistant.content());
                index++;
            } else if (message instanceof AssistantToolCallMessage) {
                ChatCompletionAssistantMessageParam.Builder assistantBuilder =
                        ChatCompletionAssistantMessageParam.builder();
                while (index < messages.size()
                        && messages.get(index) instanceof AssistantToolCallMessage toolCall) {
                    assistantBuilder.addToolCall(toAssistantToolCall(toolCall));
                    index++;
                }
                builder.addMessage(assistantBuilder.build());
            } else if (message instanceof ToolResultMessage toolResult) {
                builder.addMessage(
                        ChatCompletionToolMessageParam.builder()
                                .toolCallId(toolResult.callId())
                                .content(toolResult.output())
                                .build()
                );
                index++;
            } else {
                throw new IllegalArgumentException(
                        "不支持的 Chat Completions 消息类型：" + message.getClass().getName()
                );
            }
        }
    }

    /**
     * 把工具调用历史转换为 Chat Completions 助手工具调用对象。
     */
    private static ChatCompletionMessageFunctionToolCall toAssistantToolCall(
            AssistantToolCallMessage toolCall
    ) {
        return ChatCompletionMessageFunctionToolCall.builder()
                .id(toolCall.callId())
                .function(
                        ChatCompletionMessageFunctionToolCall.Function.builder()
                                .name(toolCall.toolName())
                                .arguments(toolCall.argumentsJson())
                                .build()
                )
                .build();
    }

    /**
     * 把 Provider 无关工具定义转换为 Chat Completions Function Tool。
     */
    private ChatCompletionFunctionTool toFunctionTool(ModelToolDefinition tool) {
        return ChatCompletionFunctionTool.builder()
                .function(
                        FunctionDefinition.builder()
                                .name(tool.name())
                                .description(tool.description())
                                .parameters(jsonCodec.toChatParameters(tool.inputSchemaJson()))
                                .strict(config.strictToolSchema())
                                .build()
                )
                .build();
    }

    /**
     * 把首个 Chat Completion 选项转换为 Runtime 标准输出。
     */
    private static ModelStep toModelStep(ChatCompletion completion) {
        if (completion.choices().isEmpty()) {
            return new ModelStep(List.of(), ModelStopReason.FAILED, usage(completion));
        }
        ChatCompletion.Choice choice = completion.choices().getFirst();
        ChatCompletionMessage message = choice.message();
        List<ModelOutput> outputs = new ArrayList<>();
        message.content().ifPresent(content -> outputs.add(new ModelTextOutput(content)));

        boolean hasToolCalls = false;
        for (ChatCompletionMessageToolCall toolCall : message.toolCalls().orElse(List.of())) {
            if (!toolCall.isFunction()) {
                continue;
            }
            ChatCompletionMessageFunctionToolCall functionCall = toolCall.asFunction();
            outputs.add(new ModelToolCallOutput(
                    functionCall.id(),
                    functionCall.function().name(),
                    functionCall.function().arguments()
            ));
            hasToolCalls = true;
        }

        ModelStopReason stopReason = hasToolCalls
                ? ModelStopReason.TOOL_CALLS
                : choice.finishReason().equals(ChatCompletion.Choice.FinishReason.LENGTH)
                        ? ModelStopReason.MAX_OUTPUT
                        : ModelStopReason.FINAL;
        return new ModelStep(outputs, stopReason, usage(completion));
    }

    /**
     * 提取 Chat Completions Token 用量，供应商未返回时使用零值占位。
     */
    private static ModelUsage usage(ChatCompletion completion) {
        return completion.usage()
                .map(value -> new ModelUsage(value.promptTokens(), value.completionTokens()))
                .orElseGet(ModelUsage::unknown);
    }

    /**
     * 阻止路由错误把其他供应商请求发送到当前客户端。
     */
    private void requireProvider(ModelRequest request) {
        if (!config.providerId().equals(request.modelRef().providerId())) {
            throw new IllegalArgumentException(
                    "模型请求供应商与 Chat Completions 网关不匹配："
                            + request.modelRef().providerId()
            );
        }
    }
}
