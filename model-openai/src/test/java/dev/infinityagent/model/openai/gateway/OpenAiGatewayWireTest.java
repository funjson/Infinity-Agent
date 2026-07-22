package dev.infinityagent.model.openai.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.message.AssistantToolCallMessage;
import dev.infinityagent.model.message.ModelMessage;
import dev.infinityagent.model.message.ProviderStateMessage;
import dev.infinityagent.model.message.ToolResultMessage;
import dev.infinityagent.model.message.UserModelMessage;
import dev.infinityagent.model.openai.client.OpenAiClientFactory;
import dev.infinityagent.model.openai.config.ChatWireProfile;
import dev.infinityagent.model.openai.config.OpenAiProviderConfig;
import dev.infinityagent.model.openai.mapping.OpenAiJsonCodec;
import dev.infinityagent.model.output.ModelProviderStateOutput;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.model.protocol.ModelProtocol;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.request.ModelToolDefinition;
import dev.infinityagent.model.stream.ModelOutputItemCompleted;
import dev.infinityagent.model.stream.ModelResponseCompleted;
import dev.infinityagent.model.stream.ModelResponseEvent;
import dev.infinityagent.model.stream.ModelResponseStream;
import dev.infinityagent.model.stream.ModelTextDelta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 使用本地 HTTP 服务验证两种线协议的真实请求与两步工具回放。
 *
 * <p>测试不读取任何 API Key，也不替换 SDK 客户端；Gateway 仍通过正式 OpenAI Java SDK 发出 HTTP 请求。</p>
 */
class OpenAiGatewayWireTest {
    private static final String BASE_INSTRUCTIONS = "  测试可信基础指令\n第二行  ";
    private final ConcurrentLinkedQueue<String> responses = new ConcurrentLinkedQueue<>();
    private final List<String> requests = java.util.Collections.synchronizedList(new ArrayList<>());
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private HttpServer server;
    private OpenAiClientFactory clientFactory;

    /**
     * 启动仅绑定回环地址的本地协议服务。
     */
    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", this::handle);
        server.start();
        clientFactory = new OpenAiClientFactory();
    }

    /**
     * 释放 SDK 客户端和本地协议服务。
     */
    @AfterEach
    void stopServer() {
        clientFactory.close();
        server.stop(0);
    }

    /**
     * 验证 Responses reasoning encrypted_content 被请求、持久化表示并在工具结果后一并回放。
     */
    @Test
    void responses工具循环保留推理状态() throws Exception {
        responses.add(responsesToolCall());
        responses.add(responsesFinal());
        ModelRef modelRef = new ModelRef("openai-test", "responses-model");
        ModelInfo modelInfo = new ModelInfo(
                modelRef,
                ModelProtocol.OPENAI_RESPONSES,
                new ModelCapabilities(true, true, true, true),
                BASE_INSTRUCTIONS,
                "default-v1",
                "default-route-v1"
        );
        OpenAiResponsesModelGateway gateway = new OpenAiResponsesModelGateway(
                provider("openai-test", ModelProtocol.OPENAI_RESPONSES),
                clientFactory,
                new OpenAiJsonCodec(jsonMapper)
        );

        ModelStep first = gateway.generate(request(modelInfo, List.of(new UserModelMessage("检查仓库"))),
                CancellationSignal.NONE);
        assertEquals(ModelStopReason.TOOL_CALLS, first.stopReason());
        ModelProviderStateOutput state = first.outputs().stream()
                .filter(ModelProviderStateOutput.class::isInstance)
                .map(ModelProviderStateOutput.class::cast)
                .findFirst()
                .orElseThrow();
        ModelToolCallOutput call = first.outputs().stream()
                .filter(ModelToolCallOutput.class::isInstance)
                .map(ModelToolCallOutput.class::cast)
                .findFirst()
                .orElseThrow();

        List<ModelMessage> secondHistory = List.of(
                new UserModelMessage("检查仓库"),
                new ProviderStateMessage(
                        state.providerId(), state.protocol(), state.stateType(),
                        state.rawPayload(), state.replayable()
                ),
                new AssistantToolCallMessage(call.callId(), call.toolName(), call.argumentsJson()),
                new ToolResultMessage(call.callId(), call.toolName(), true, "README")
        );
        ModelStep second = gateway.generate(request(modelInfo, secondHistory), CancellationSignal.NONE);
        assertEquals(ModelStopReason.FINAL, second.stopReason());

        JsonNode firstRequest = jsonMapper.readTree(requests.get(0));
        assertEquals(BASE_INSTRUCTIONS, firstRequest.get("instructions").stringValue());
        assertTrue(firstRequest.get("include").toString().contains("reasoning.encrypted_content"));
        JsonNode secondRequest = jsonMapper.readTree(requests.get(1));
        assertTrue(secondRequest.get("input").toString().contains("encrypted_content"));
        assertTrue(secondRequest.get("input").toString().contains("function_call_output"));
    }

    /**
     * 验证兼容 Chat 默认使用 system/max_tokens，复合 assistant 消息保留 reasoning_content。
     */
    @Test
    void chat工具循环使用兼容字段并保留复合助手消息() throws Exception {
        responses.add(chatToolCall());
        responses.add(chatFinal());
        ModelRef modelRef = new ModelRef("chat-test", "chat-model");
        ModelInfo modelInfo = new ModelInfo(
                modelRef,
                ModelProtocol.OPENAI_CHAT_COMPLETIONS,
                new ModelCapabilities(true, false, false, true),
                BASE_INSTRUCTIONS,
                "default-v1",
                "default-route-v1"
        );
        ChatWireProfile profile = new ChatWireProfile(
                dev.infinityagent.model.openai.config.ChatInstructionRole.SYSTEM,
                dev.infinityagent.model.openai.config.ChatTokenLimitField.MAX_TOKENS,
                false,
                false,
                true,
                false
        );
        OpenAiChatCompletionsModelGateway gateway = new OpenAiChatCompletionsModelGateway(
                provider("chat-test", ModelProtocol.OPENAI_CHAT_COMPLETIONS),
                profile,
                clientFactory,
                new OpenAiJsonCodec(jsonMapper)
        );

        ModelStep first = gateway.generate(request(modelInfo, List.of(new UserModelMessage("检查仓库"))),
                CancellationSignal.NONE);
        ModelProviderStateOutput state = first.outputs().stream()
                .filter(ModelProviderStateOutput.class::isInstance)
                .map(ModelProviderStateOutput.class::cast)
                .findFirst()
                .orElseThrow();
        ModelToolCallOutput call = first.outputs().stream()
                .filter(ModelToolCallOutput.class::isInstance)
                .map(ModelToolCallOutput.class::cast)
                .findFirst()
                .orElseThrow();
        gateway.generate(request(modelInfo, List.of(
                new UserModelMessage("检查仓库"),
                new ProviderStateMessage(
                        state.providerId(), state.protocol(), state.stateType(),
                        state.rawPayload(), state.replayable()
                ),
                new dev.infinityagent.model.message.AssistantTextMessage("正在检查"),
                new AssistantToolCallMessage(call.callId(), call.toolName(), call.argumentsJson()),
                new ToolResultMessage(call.callId(), call.toolName(), true, "README")
        )), CancellationSignal.NONE);

        JsonNode firstRequest = jsonMapper.readTree(requests.get(0));
        assertEquals("system", firstRequest.get("messages").get(0).get("role").stringValue());
        assertEquals(
                BASE_INSTRUCTIONS,
                firstRequest.get("messages").get(0).get("content").stringValue()
        );
        assertNotNull(firstRequest.get("max_tokens"));
        assertFalse(firstRequest.has("max_completion_tokens"));
        assertFalse(firstRequest.has("parallel_tool_calls"));
        assertFalse(firstRequest.get("tools").get(0).get("function").has("strict"));

        JsonNode secondRequest = jsonMapper.readTree(requests.get(1));
        JsonNode assistant = secondRequest.get("messages").get(2);
        assertEquals("assistant", assistant.get("role").stringValue());
        assertEquals("正在检查", assistant.get("content").stringValue());
        assertEquals("保留推理", assistant.get("reasoning_content").stringValue());
        assertEquals("call-1", assistant.get("tool_calls").get(0).get("id").stringValue());
    }

    /** 验证已显式声明 developer 兼容能力的端点使用 developer 承载基础指令。 */
    @Test
    void chat基础指令按显式WireProfile映射Developer角色() throws Exception {
        responses.add(chatFinal());
        ModelInfo modelInfo = chatModelInfo();
        ChatWireProfile profile = new ChatWireProfile(
                dev.infinityagent.model.openai.config.ChatInstructionRole.DEVELOPER,
                dev.infinityagent.model.openai.config.ChatTokenLimitField.MAX_TOKENS,
                false,
                false,
                false,
                false
        );
        OpenAiChatCompletionsModelGateway gateway = new OpenAiChatCompletionsModelGateway(
                provider("chat-test", ModelProtocol.OPENAI_CHAT_COMPLETIONS),
                profile,
                clientFactory,
                new OpenAiJsonCodec(jsonMapper)
        );

        gateway.generate(
                request(modelInfo, List.of(new UserModelMessage("检查仓库"))),
                CancellationSignal.NONE
        );

        JsonNode message = jsonMapper.readTree(requests.getFirst()).get("messages").get(0);
        assertEquals("developer", message.get("role").stringValue());
        assertEquals(BASE_INSTRUCTIONS, message.get("content").stringValue());
    }

    /**
     * 验证长度截断时即使载荷带有工具调用，也不会进入 Tool Harness。
     */
    @Test
    void chat长度截断不派发未完整工具调用() {
        responses.add(chatLengthWithToolCall());
        ModelInfo modelInfo = chatModelInfo();

        ModelStep step = chatGateway().generate(
                request(modelInfo, List.of(new UserModelMessage("检查仓库"))),
                CancellationSignal.NONE
        );

        assertEquals(ModelStopReason.MAX_OUTPUT, step.stopReason());
        assertFalse(step.outputs().stream().anyMatch(ModelToolCallOutput.class::isInstance));
        assertTrue(step.outputs().stream().anyMatch(ModelProviderStateOutput.class::isInstance));
    }

    /**
     * 验证 Responses 的不完整与失败终态只保留明确完成的非工具事实。
     */
    @Test
    void responses非正常终态不派发工具调用() {
        responses.add(responsesIncompleteWithToolCall());
        responses.add(responsesFailedWithToolCall());
        ModelRef modelRef = new ModelRef("openai-test", "responses-model");
        ModelInfo modelInfo = new ModelInfo(
                modelRef,
                ModelProtocol.OPENAI_RESPONSES,
                new ModelCapabilities(true, true, true, true),
                BASE_INSTRUCTIONS,
                "default-v1",
                "default-route-v1"
        );
        OpenAiResponsesModelGateway gateway = new OpenAiResponsesModelGateway(
                provider("openai-test", ModelProtocol.OPENAI_RESPONSES),
                clientFactory,
                new OpenAiJsonCodec(jsonMapper)
        );

        ModelStep incomplete = gateway.generate(
                request(modelInfo, List.of(new UserModelMessage("检查仓库"))),
                CancellationSignal.NONE
        );
        ModelStep failed = gateway.generate(
                request(modelInfo, List.of(new UserModelMessage("检查仓库"))),
                CancellationSignal.NONE
        );

        assertEquals(ModelStopReason.MAX_OUTPUT, incomplete.stopReason());
        assertEquals(ModelStopReason.FAILED, failed.stopReason());
        assertTrue(incomplete.outputs().stream().anyMatch(ModelProviderStateOutput.class::isInstance));
        assertTrue(failed.outputs().stream().anyMatch(ModelProviderStateOutput.class::isInstance));
        assertFalse(incomplete.outputs().stream().anyMatch(ModelToolCallOutput.class::isInstance));
        assertFalse(failed.outputs().stream().anyMatch(ModelToolCallOutput.class::isInstance));
    }

    /**
     * 验证两个线协议的拒绝和内容过滤都是工具派发前的终止条件。
     */
    @Test
    void 协议拒绝与内容过滤不得继续运行() {
        ModelInfo modelInfo = chatModelInfo();
        responses.add(chatRefusal());
        assertThrows(ModelException.class, () -> chatGateway().generate(
                request(modelInfo, List.of(new UserModelMessage("检查仓库"))),
                CancellationSignal.NONE
        ));

        responses.add(chatContentFilter());
        assertThrows(ModelException.class, () -> chatGateway().generate(
                request(modelInfo, List.of(new UserModelMessage("检查仓库"))),
                CancellationSignal.NONE
        ));

        ModelRef responsesRef = new ModelRef("openai-test", "responses-model");
        ModelInfo responsesInfo = new ModelInfo(
                responsesRef,
                ModelProtocol.OPENAI_RESPONSES,
                new ModelCapabilities(true, true, true, true),
                BASE_INSTRUCTIONS,
                "default-v1",
                "default-route-v1"
        );
        responses.add(responsesIncompleteContentFilter());
        OpenAiResponsesModelGateway responsesGateway = new OpenAiResponsesModelGateway(
                provider("openai-test", ModelProtocol.OPENAI_RESPONSES),
                clientFactory,
                new OpenAiJsonCodec(jsonMapper)
        );
        assertThrows(ModelException.class, () -> responsesGateway.generate(
                request(responsesInfo, List.of(new UserModelMessage("检查仓库"))),
                CancellationSignal.NONE
        ));
    }

    /**
     * 验证 Chat SSE 通过正式异步 SDK 进入 pull Runtime，并保留文本与 Usage 终态。
     */
    @Test
    void chat流式文本与Usage归一为类型化事件() throws Exception {
        responses.add(chatStreamingFinal());
        ModelInfo modelInfo = chatModelInfo();
        ChatWireProfile profile = new ChatWireProfile(
                dev.infinityagent.model.openai.config.ChatInstructionRole.SYSTEM,
                dev.infinityagent.model.openai.config.ChatTokenLimitField.MAX_TOKENS,
                false,
                false,
                false,
                true
        );
        OpenAiChatCompletionsModelGateway gateway = new OpenAiChatCompletionsModelGateway(
                streamingProvider("chat-test", ModelProtocol.OPENAI_CHAT_COMPLETIONS),
                profile,
                clientFactory,
                new OpenAiJsonCodec(jsonMapper)
        );
        List<ModelResponseEvent> events = new ArrayList<>();

        try (ModelResponseStream stream = gateway.openStream(
                request(modelInfo, List.of(new UserModelMessage("检查仓库"))),
                CancellationSignal.NONE
        )) {
            while (true) {
                var event = stream.next(CancellationSignal.NONE);
                if (event.isEmpty()) {
                    break;
                }
                events.add(event.orElseThrow());
            }
        }

        assertEquals(
                List.of("完", "成"),
                events.stream()
                        .filter(ModelTextDelta.class::isInstance)
                        .map(ModelTextDelta.class::cast)
                        .map(ModelTextDelta::delta)
                        .toList()
        );
        assertTrue(events.stream().anyMatch(ModelOutputItemCompleted.class::isInstance));
        ModelResponseCompleted terminal = events.stream()
                .filter(ModelResponseCompleted.class::isInstance)
                .map(ModelResponseCompleted.class::cast)
                .findFirst()
                .orElseThrow();
        assertEquals(3, terminal.usage().inputTokens());
        assertEquals(2, terminal.usage().outputTokens());

        JsonNode wireRequest = jsonMapper.readTree(requests.getFirst());
        assertTrue(wireRequest.get("stream").booleanValue());
        assertTrue(wireRequest.get("stream_options").get("include_usage").booleanValue());
    }

    /**
     * 创建开启基础工具能力的 Chat 模型信息。
     */
    private static ModelInfo chatModelInfo() {
        ModelRef modelRef = new ModelRef("chat-test", "chat-model");
        return new ModelInfo(
                modelRef,
                ModelProtocol.OPENAI_CHAT_COMPLETIONS,
                new ModelCapabilities(true, false, false, true),
                BASE_INSTRUCTIONS,
                "default-v1",
                "default-route-v1"
        );
    }

    /**
     * 创建使用兼容默认线协议的 Chat 网关。
     */
    private OpenAiChatCompletionsModelGateway chatGateway() {
        return new OpenAiChatCompletionsModelGateway(
                provider("chat-test", ModelProtocol.OPENAI_CHAT_COMPLETIONS),
                ChatWireProfile.compatibleDefault(),
                clientFactory,
                new OpenAiJsonCodec(jsonMapper)
        );
    }

    /**
     * 创建指向本地协议服务的脱敏供应商配置。
     */
    private OpenAiProviderConfig provider(String providerId, ModelProtocol protocol) {
        return new OpenAiProviderConfig(
                providerId,
                protocol,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "test-token-not-a-secret",
                Duration.ofSeconds(5)
        );
    }

    /** 创建启用流式端点的本地供应商配置。 */
    private OpenAiProviderConfig streamingProvider(String providerId, ModelProtocol protocol) {
        return new OpenAiProviderConfig(
                providerId,
                protocol,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "test-token-not-a-secret",
                Duration.ofSeconds(5),
                true
        );
    }

    /**
     * 创建带一个只读工具定义的模型请求。
     */
    private static ModelRequest request(ModelInfo modelInfo, List<ModelMessage> messages) {
        return new ModelRequest(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                1, 1, 1, "a".repeat(64), modelInfo.modelRef(), modelInfo,
                modelInfo.baseInstructions(), messages,
                List.of(new ModelToolDefinition(
                        "read_file", "读取文件",
                        "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}},\"required\":[\"path\"]}"
                )),
                1024
        );
    }

    /**
     * 记录请求并返回队列中的协议响应。
     */
    private void handle(HttpExchange exchange) throws IOException {
        requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String response = responses.remove();
        byte[] body = response.getBytes(StandardCharsets.UTF_8);
        boolean streaming = response.startsWith("data:");
        exchange.getResponseHeaders().add(
                "Content-Type",
                streaming ? "text/event-stream" : "application/json"
        );
        exchange.sendResponseHeaders(200, streaming ? 0 : body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    /**
     * 返回带 reasoning 与 Function Call 的 Responses 响应。
     */
    private static String responsesToolCall() {
        return """
                {"id":"resp-1","object":"response","created_at":1,"status":"completed",
                 "model":"responses-model","output":[
                   {"id":"reason-1","type":"reasoning","summary":[],"encrypted_content":"cipher","status":"completed"},
                   {"id":"function-1","type":"function_call","call_id":"call-1","name":"read_file",
                    "arguments":"{\\\"path\\\":\\\"README.md\\\"}","status":"completed"}],
                 "parallel_tool_calls":true,"tools":[],"tool_choice":"auto",
                 "usage":{"input_tokens":10,"input_tokens_details":{"cached_tokens":0},
                 "output_tokens":5,"output_tokens_details":{"reasoning_tokens":2},"total_tokens":15}}
                """;
    }

    /**
     * 返回最终文本 Responses 响应。
     */
    private static String responsesFinal() {
        return """
                {"id":"resp-2","object":"response","created_at":2,"status":"completed",
                 "model":"responses-model","output":[{"id":"msg-1","type":"message","status":"completed",
                 "role":"assistant","content":[{"type":"output_text","text":"完成","annotations":[]}]}],
                 "parallel_tool_calls":true,"tools":[],"tool_choice":"auto"}
                """;
    }

    /**
     * 返回带 reasoning_content 与 Function Call 的 Chat 响应。
     */
    private static String chatToolCall() {
        return """
                {"id":"chat-1","object":"chat.completion","created":1,"model":"chat-model","choices":[
                  {"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","content":"正在检查",
                   "reasoning_content":"保留推理","tool_calls":[{"id":"call-1","type":"function",
                   "function":{"name":"read_file","arguments":"{\\\"path\\\":\\\"README.md\\\"}"}}]}}]}
                """;
    }

    /**
     * 返回最终文本 Chat 响应。
     */
    private static String chatFinal() {
        return """
                {"id":"chat-2","object":"chat.completion","created":2,"model":"chat-model","choices":[
                  {"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"完成"}}]}
                """;
    }

    /** 返回带文本增量和最终 Usage-only Chunk 的 Chat SSE。 */
    private static String chatStreamingFinal() {
        return """
                data: {"id":"chat-stream","object":"chat.completion.chunk","created":1,"model":"chat-model","choices":[{"index":0,"delta":{"role":"assistant","content":"完"},"finish_reason":null}]}

                data: {"id":"chat-stream","object":"chat.completion.chunk","created":1,"model":"chat-model","choices":[{"index":0,"delta":{"content":"成"},"finish_reason":null}]}

                data: {"id":"chat-stream","object":"chat.completion.chunk","created":1,"model":"chat-model","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

                data: {"id":"chat-stream","object":"chat.completion.chunk","created":1,"model":"chat-model","choices":[],"usage":{"prompt_tokens":3,"completion_tokens":2,"total_tokens":5}}

                data: [DONE]

                """;
    }

    /**
     * 返回带工具调用但以长度上限终止的 Chat 响应。
     */
    private static String chatLengthWithToolCall() {
        return """
                {"id":"chat-length","object":"chat.completion","created":3,"model":"chat-model","choices":[
                  {"index":0,"finish_reason":"length","message":{"role":"assistant","content":"未完成",
                   "reasoning_content":"已完成推理片段",
                   "tool_calls":[{"id":"call-incomplete","type":"function",
                   "function":{"name":"read_file","arguments":"{\\\"path\\\":\\\"READ"}}]}}]}
                """;
    }

    /**
     * 返回保留完成推理项、但以 incomplete 终止的 Responses 响应。
     */
    private static String responsesIncompleteWithToolCall() {
        return """
                {"id":"resp-incomplete","object":"response","created_at":3,"status":"incomplete",
                 "model":"responses-model","output":[
                   {"id":"reason-incomplete","type":"reasoning","summary":[],
                    "encrypted_content":"cipher-incomplete","status":"completed"},
                   {"id":"function-incomplete","type":"function_call","call_id":"call-incomplete",
                    "name":"read_file","arguments":"{\\\"path\\\":\\\"READ","status":"incomplete"}],
                 "parallel_tool_calls":true,"tools":[],"tool_choice":"auto",
                 "incomplete_details":{"reason":"max_output_tokens"}}
                """;
    }

    /**
     * 返回由内容策略终止的 Responses incomplete 响应。
     */
    private static String responsesIncompleteContentFilter() {
        return """
                {"id":"resp-filter","object":"response","created_at":5,"status":"incomplete",
                 "model":"responses-model","output":[
                   {"id":"message-filter","type":"message","role":"assistant","status":"incomplete",
                    "content":[{"type":"output_text","text":"不得展示的片段","annotations":[]}]}],
                 "parallel_tool_calls":true,"tools":[],"tool_choice":"auto",
                 "incomplete_details":{"reason":"content_filter"}}
                """;
    }

    /**
     * 返回保留完成推理项、但由供应商明确标记失败的 Responses 响应。
     */
    private static String responsesFailedWithToolCall() {
        return """
                {"id":"resp-failed","object":"response","created_at":4,"status":"failed",
                 "model":"responses-model","output":[
                   {"id":"reason-failed","type":"reasoning","summary":[],
                    "encrypted_content":"cipher-failed","status":"completed"},
                   {"id":"function-failed","type":"function_call","call_id":"call-failed",
                    "name":"read_file","arguments":"{\\\"path\\\":\\\"README.md\\\"}","status":"completed"}],
                 "parallel_tool_calls":true,"tools":[],"tool_choice":"auto",
                 "error":{"code":"server_error","message":"provider failed"}}
                """;
    }

    /**
     * 返回带明确 refusal 的 Chat 响应。
     */
    private static String chatRefusal() {
        return """
                {"id":"chat-refusal","object":"chat.completion","created":4,"model":"chat-model","choices":[
                  {"index":0,"finish_reason":"stop","message":{"role":"assistant","content":null,
                   "refusal":"cannot comply"}}]}
                """;
    }

    /**
     * 返回内容策略终止的 Chat 响应。
     */
    private static String chatContentFilter() {
        return """
                {"id":"chat-filter","object":"chat.completion","created":5,"model":"chat-model","choices":[
                  {"index":0,"finish_reason":"content_filter","message":{"role":"assistant","content":""}}]}
                """;
    }
}
