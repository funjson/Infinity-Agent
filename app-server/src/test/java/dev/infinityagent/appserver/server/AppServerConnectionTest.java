package dev.infinityagent.appserver.server;

import dev.infinityagent.appserver.protocol.AgentItemView;
import dev.infinityagent.appserver.protocol.ApprovalDecisionParams;
import dev.infinityagent.appserver.protocol.ApprovalView;
import dev.infinityagent.appserver.protocol.ModelCapabilitiesView;
import dev.infinityagent.appserver.protocol.ModelView;
import dev.infinityagent.appserver.protocol.SubmissionView;
import dev.infinityagent.appserver.protocol.ThreadStartParams;
import dev.infinityagent.appserver.protocol.ThreadView;
import dev.infinityagent.appserver.protocol.TurnInterruptParams;
import dev.infinityagent.appserver.protocol.TurnStartParams;
import dev.infinityagent.appserver.protocol.TurnSteerParams;
import dev.infinityagent.appserver.protocol.TurnView;
import dev.infinityagent.appserver.spi.AppServerBackend;
import dev.infinityagent.appserver.transport.JsonLineWriter;
import dev.infinityagent.appserver.transport.StdioAppServer;
import dev.infinityagent.model.stream.ModelStreamContext;
import dev.infinityagent.model.stream.ModelTextDelta;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.StringWriter;
import java.io.StringReader;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证初始化状态机、订阅回放和 delta 投影。
 */
class AppServerConnectionTest {
    private static final UUID THREAD_ID = UUID.fromString(
            "00000000-0000-0000-0000-000000000001"
    );
    private static final UUID TURN_ID = UUID.fromString(
            "00000000-0000-0000-0000-000000000002"
    );
    private static final UUID TASK_ID = UUID.fromString(
            "00000000-0000-0000-0000-000000000003"
    );
    private static final UUID STEP_ID = UUID.fromString(
            "00000000-0000-0000-0000-000000000004"
    );

    /** 初始化完成前拒绝业务请求。 */
    @Test
    void rejectsRequestsBeforeInitialization() throws Exception {
        StringWriter sink = new StringWriter();
        JsonLineWriter writer = new JsonLineWriter(sink, 16);
        try (AppServerConnection connection = new AppServerConnection(
                JsonMapper.builder().build(),
                writer,
                new FakeBackend(),
                "test"
        )) {
            connection.handleLine("""
                    {"id":"1","method":"thread/list","params":{"limit":20}}
                    """);
            awaitText(sink, "\"code\":-32002");
        }
    }

    /** 拒绝已经淘汰的协议版本，避免客户端在事件语义不一致时继续运行。 */
    @Test
    void rejectsLegacyProtocolVersion() throws Exception {
        StringWriter sink = new StringWriter();
        JsonLineWriter writer = new JsonLineWriter(sink, 16);
        try (AppServerConnection connection = new AppServerConnection(
                JsonMapper.builder().build(),
                writer,
                new FakeBackend(),
                "test"
        )) {
            connection.handleLine("""
                    {"id":"1","method":"initialize","params":{
                      "clientInfo":{"name":"legacy-client","version":"1"},
                      "protocolVersion":1
                    }}
                    """);

            awaitText(sink, "\"code\":-32602");
            assertTrue(!sink.toString().contains("\"protocolVersion\":2"));
        }
    }

    /** 初始化、订阅和模型 delta 均使用同一连接输出线程。 */
    @Test
    void initializesReplaysItemsAndPublishesDelta() throws Exception {
        StringWriter sink = new StringWriter();
        JsonLineWriter writer = new JsonLineWriter(sink, 32);
        try (AppServerConnection connection = new AppServerConnection(
                JsonMapper.builder().build(),
                writer,
                new FakeBackend(),
                "test"
        )) {
            connection.handleLine("""
                    {"id":"1","method":"initialize","params":{
                      "clientInfo":{"name":"test-client","version":"1"},
                      "protocolVersion":2
                    }}
                    """);
            connection.handleLine("{\"method\":\"initialized\",\"params\":{}}");
            connection.handleLine("""
                    {"id":"2","method":"thread/subscribe","params":{
                      "threadId":"00000000-0000-0000-0000-000000000001",
                      "afterSequence":0
                    }}
                    """);
            connection.onEvent(new ModelTextDelta(
                    new ModelStreamContext(THREAD_ID, TURN_ID, TASK_ID, STEP_ID, 1),
                    1,
                    0,
                    0,
                    "增量"
            ));

            awaitText(sink, "\"method\":\"item/completed\"");
            awaitText(sink, "\"method\":\"item/agentMessage/delta\"");
            assertTrue(sink.toString().contains("\"protocolVersion\":2"));
            assertTrue(sink.toString().contains("\"outputIndex\":0"));
            assertTrue(sink.toString().contains("\"contentIndex\":0"));
        }
    }

    /** 模型目录只返回脱敏协议投影，并保持稳定结果形状。 */
    @Test
    void listsSanitizedModels() throws Exception {
        StringWriter sink = new StringWriter();
        JsonLineWriter writer = new JsonLineWriter(sink, 16);
        try (AppServerConnection connection = new AppServerConnection(
                JsonMapper.builder().build(),
                writer,
                new FakeBackend(),
                "test"
        )) {
            connection.handleLine("""
                    {"id":"1","method":"initialize","params":{
                      "clientInfo":{"name":"test-client","version":"1"},
                      "protocolVersion":2
                    }}
                    """);
            connection.handleLine("{\"method\":\"initialized\",\"params\":{}}");
            connection.handleLine("""
                    {"id":"2","method":"model/list","params":{}}
                    """);

            awaitText(sink, "\"providerId\":\"deepseek\"");
            String output = sink.toString();
            assertTrue(output.contains("\"nextCursor\":null"));
            assertTrue(!output.contains("baseInstructions"));
            assertTrue(!output.contains("apiKey"));
            assertTrue(!output.contains("providerRouteFingerprint"));
        }
    }

    /** 通过真实 StdioAppServer 往返验证协议版本、模型目录和中文 UTF-8 正文。 */
    @Test
    void exchangesChineseJsonLinesThroughStdioTransport() throws Exception {
        // JSONL 的每个协议对象必须严格占一行，不能为了测试可读性拆成多行 JSON。
        String input = String.join("\n",
                "{\"id\":\"1\",\"method\":\"initialize\",\"params\":{"
                        + "\"clientInfo\":{\"name\":\"中文客户端\",\"version\":\"1\"},"
                        + "\"protocolVersion\":2}}",
                "{\"method\":\"initialized\",\"params\":{}}",
                "{\"id\":\"2\",\"method\":\"model/list\",\"params\":{}}",
                "{\"method\":\"shutdown\",\"params\":{}}",
                ""
        );
        StringWriter sink = new StringWriter();
        try (StdioAppServer server = new StdioAppServer(
                new StringReader(input),
                sink,
                output -> new AppServerConnection(
                        JsonMapper.builder().build(),
                        output,
                        new FakeBackend(),
                        "中文服务端"
                )
        )) {
            server.serve();
        }

        String output = sink.toString();
        assertTrue(output.contains("\"protocolVersion\":2"));
        assertTrue(output.contains("\"providerId\":\"deepseek\""));
        assertTrue(output.contains("\"serverVersion\":\"中文服务端\""));
    }

    /** 有界等待异步单写线程刷新目标文本。 */
    private static void awaitText(StringWriter sink, String expected) throws Exception {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(2).toNanos();
        while (System.nanoTime() < deadline) {
            if (sink.toString().contains(expected)) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("未收到预期输出: " + expected + "\n" + sink);
    }

    /** 为协议测试提供不启动 Runtime 的确定性后端。 */
    private static final class FakeBackend implements AppServerBackend {
        /** 返回固定的脱敏模型目录。 */
        @Override
        public List<ModelView> listModels() {
            return List.of(new ModelView(
                    "deepseek",
                    "deepseek-chat",
                    "OPENAI_CHAT_COMPLETIONS",
                    new ModelCapabilitiesView(true, false, false, true)
            ));
        }

        /** 返回固定 Thread。 */
        @Override
        public ThreadView startThread(ThreadStartParams params) {
            return thread();
        }

        /** 返回固定 Thread。 */
        @Override
        public ThreadView readThread(UUID threadId) {
            return thread();
        }

        /** 返回固定 Thread 列表。 */
        @Override
        public List<ThreadView> listThreads(int limit) {
            return List.of(thread());
        }

        /** 返回空 Turn 列表。 */
        @Override
        public List<TurnView> listTurns(UUID threadId, int limit) {
            return List.of();
        }

        /** 首次游标返回一个权威 Item。 */
        @Override
        public List<AgentItemView> listItems(UUID threadId, long afterExclusive, int limit) {
            return afterExclusive < 1 ? List.of(item()) : List.of();
        }

        /** 返回一个最近 Item。 */
        @Override
        public List<AgentItemView> listRecentItems(UUID threadId, int limit) {
            return List.of(item());
        }

        /** 返回固定 Turn 回执。 */
        @Override
        public SubmissionView startTurn(TurnStartParams params) {
            return submission();
        }

        /** 返回固定 Steer 回执。 */
        @Override
        public SubmissionView steerTurn(TurnSteerParams params) {
            return submission();
        }

        /** 接受中断。 */
        @Override
        public boolean interruptTurn(TurnInterruptParams params) {
            return true;
        }

        /** 当前测试没有审批。 */
        @Override
        public Optional<ApprovalView> findApproval(UUID requestId) {
            return Optional.empty();
        }

        /** 当前测试不执行审批。 */
        @Override
        public Object decideApproval(
                UUID requestId,
                int expectedTaskAttempt,
                ApprovalDecisionParams decision
        ) {
            return "ok";
        }

        /** 构造固定 Thread。 */
        private static ThreadView thread() {
            return new ThreadView(
                    THREAD_ID,
                    "fake",
                    "deterministic-v1",
                    "default",
                    ".",
                    "IDLE",
                    1
            );
        }

        /** 构造固定 Item。 */
        private static AgentItemView item() {
            return new AgentItemView(
                    1,
                    UUID.randomUUID(),
                    THREAD_ID,
                    TURN_ID,
                    TASK_ID,
                    STEP_ID,
                    "MODEL_TEXT",
                    "{\"text\":\"done\"}",
                    Instant.parse("2026-07-26T00:00:00Z")
            );
        }

        /** 构造固定提交回执。 */
        private static SubmissionView submission() {
            return new SubmissionView(
                    UUID.randomUUID(),
                    THREAD_ID,
                    TURN_ID,
                    TASK_ID,
                    "STARTED"
            );
        }
    }
}
