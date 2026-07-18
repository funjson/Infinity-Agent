package dev.infinityagent.model.openai.gateway;

import com.openai.client.OpenAIClient;
import com.openai.models.ChatModel;
import com.openai.models.responses.EasyInputMessage;
import com.openai.models.responses.FunctionTool;
import com.openai.models.responses.Response;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseFunctionToolCall;
import com.openai.models.responses.ResponseInputItem;
import com.openai.models.responses.ResponseOutputItem;
import com.openai.models.responses.ResponseStatus;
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
 * 使用官方 OpenAI Java SDK 调用 Responses API。
 */
public final class OpenAiResponsesModelGateway implements ModelGateway {
    private final OpenAiProviderConfig config;
    private final OpenAiClientFactory clientFactory;
    private final OpenAiJsonCodec jsonCodec;

    /**
     * 创建 Responses API 模型网关。
     *
     * @param config 供应商配置
     * @param clientFactory SDK 客户端工厂
     * @param jsonCodec 工具参数结构转换器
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
     * 把 Runtime 模型请求转换为 Responses API 调用，并标准化返回文本和工具调用。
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
            Response response = client.responses().create(buildParams(request));
            cancellationSignal.throwIfCancellationRequested();
            return toModelStep(response);
        } catch (RuntimeException failure) {
            throw OpenAiErrorMapper.map(failure);
        }
    }

    /**
     * 构建包含完整会话历史、工具目录和输出预算的 Responses 请求。
     */
    private ResponseCreateParams buildParams(ModelRequest request) {
        ResponseCreateParams.Builder builder = ResponseCreateParams.builder()
                .model(ChatModel.of(request.modelRef().modelId()))
                .input(ResponseCreateParams.Input.ofResponse(toInputItems(request.messages())))
                .parallelToolCalls(request.parallelToolCalls())
                .maxOutputTokens((long) request.maxOutputTokens());

        for (ModelToolDefinition tool : request.tools()) {
            builder.addTool(toFunctionTool(tool));
        }
        return builder.build();
    }

    /**
     * 把 Provider 无关工具定义转换为 Responses Function Tool。
     */
    private FunctionTool toFunctionTool(ModelToolDefinition tool) {
        return FunctionTool.builder()
                .name(tool.name())
                .description(tool.description())
                .parameters(jsonCodec.toResponsesParameters(tool.inputSchemaJson()))
                .strict(config.strictToolSchema())
                .build();
    }

    /**
     * 按原始顺序转换模型历史，确保工具调用与工具结果的调用标识保持一致。
     */
    private List<ResponseInputItem> toInputItems(List<ModelMessage> messages) {
        List<ResponseInputItem> inputs = new ArrayList<>(messages.size());
        for (ModelMessage message : messages) {
            inputs.add(toInputItem(message));
        }
        return inputs;
    }

    /**
     * 转换一条 Provider 无关模型消息为 Responses 输入项。
     */
    private ResponseInputItem toInputItem(ModelMessage message) {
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
            return ResponseInputItem.ofFunctionCall(
                    ResponseFunctionToolCall.builder()
                            .callId(toolCall.callId())
                            .name(toolCall.toolName())
                            .arguments(toolCall.argumentsJson())
                            .build()
            );
        }
        if (message instanceof ToolResultMessage toolResult) {
            return ResponseInputItem.ofFunctionCallOutput(
                    ResponseInputItem.FunctionCallOutput.builder()
                            .callId(toolResult.callId())
                            .output(toolResult.output())
                            .build()
            );
        }
        throw new IllegalArgumentException("不支持的 Responses 消息类型：" + message.getClass().getName());
    }

    /**
     * 创建带指定角色的文本输入项。
     */
    private static ResponseInputItem textMessage(String content, EasyInputMessage.Role role) {
        return ResponseInputItem.ofEasyInputMessage(
                EasyInputMessage.builder()
                        .content(content)
                        .role(role)
                        .build()
        );
    }

    /**
     * 把 Responses 输出数组转换为 Runtime 文本和工具调用，并保留供应商原始顺序。
     */
    private ModelStep toModelStep(Response response) {
        List<ModelOutput> outputs = new ArrayList<>();
        boolean hasToolCalls = false;
        for (ResponseOutputItem item : response.output()) {
            if (item.isMessage()) {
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
                hasToolCalls = true;
            }
        }

        ModelStopReason stopReason = stopReason(response, hasToolCalls);
        ModelUsage usage = response.usage()
                .map(value -> new ModelUsage(value.inputTokens(), value.outputTokens()))
                .orElseGet(ModelUsage::unknown);
        return new ModelStep(outputs, stopReason, usage);
    }

    /**
     * 根据工具调用和 Responses 状态确定 Runtime 停止原因。
     */
    private static ModelStopReason stopReason(Response response, boolean hasToolCalls) {
        if (hasToolCalls) {
            return ModelStopReason.TOOL_CALLS;
        }
        return response.status()
                .map(status -> status.equals(ResponseStatus.INCOMPLETE)
                        ? ModelStopReason.MAX_OUTPUT
                        : status.equals(ResponseStatus.FAILED)
                                ? ModelStopReason.FAILED
                                : ModelStopReason.FINAL)
                .orElse(ModelStopReason.FINAL);
    }

    /**
     * 阻止路由错误把其他供应商请求发送到当前客户端。
     */
    private void requireProvider(ModelRequest request) {
        if (!config.providerId().equals(request.modelRef().providerId())) {
            throw new IllegalArgumentException(
                    "模型请求供应商与 Responses 网关不匹配：" + request.modelRef().providerId()
            );
        }
    }
}
