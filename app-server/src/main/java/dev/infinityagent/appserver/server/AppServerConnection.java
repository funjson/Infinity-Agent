package dev.infinityagent.appserver.server;

import dev.infinityagent.appserver.protocol.AgentItemView;
import dev.infinityagent.appserver.protocol.ApprovalDecisionParams;
import dev.infinityagent.appserver.protocol.ApprovalView;
import dev.infinityagent.appserver.protocol.InitializeParams;
import dev.infinityagent.appserver.protocol.InitializeResult;
import dev.infinityagent.appserver.protocol.ModelDeltaView;
import dev.infinityagent.appserver.protocol.ModelListResult;
import dev.infinityagent.appserver.protocol.ThreadListParams;
import dev.infinityagent.appserver.protocol.ThreadReadParams;
import dev.infinityagent.appserver.protocol.ThreadReadResult;
import dev.infinityagent.appserver.protocol.ThreadStartParams;
import dev.infinityagent.appserver.protocol.ThreadSubscriptionParams;
import dev.infinityagent.appserver.protocol.TurnInterruptParams;
import dev.infinityagent.appserver.protocol.TurnStartParams;
import dev.infinityagent.appserver.protocol.TurnSteerParams;
import dev.infinityagent.appserver.spi.AppServerBackend;
import dev.infinityagent.appserver.transport.JsonLineWriter;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.model.stream.ModelStreamEvent;
import dev.infinityagent.model.stream.ModelStreamObserver;
import dev.infinityagent.model.stream.ModelTextDelta;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 管理一个 App Server 客户端连接的协议状态、订阅和服务端请求。
 *
 * <p>连接只负责协议投影。Thread 写入顺序、Task 调度、中断升级和恢复仍由 Agent Runtime
 * 保证，避免在客户端边界创建第二套异步编排。</p>
 */
public final class AppServerConnection implements ModelStreamObserver, AutoCloseable {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(AppServerConnection.class);
    private static final int ITEM_PAGE_SIZE = 200;
    private static final int MAX_ITEMS_PER_SIGNAL = 2_000;
    private static final Set<String> PRE_INITIALIZE_METHODS = Set.of("initialize");

    private final JsonMapper jsonMapper;
    private final JsonLineWriter output;
    private final AppServerBackend backend;
    private final String serverVersion;
    private final ConcurrentHashMap<UUID, Long> subscriptions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PendingApproval> pendingApprovals =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, String> approvalRequestIds = new ConcurrentHashMap<>();
    private final AtomicReference<ConnectionState> state =
            new AtomicReference<>(ConnectionState.NEW);
    private final AtomicBoolean shutdownRequested = new AtomicBoolean();

    /** 创建一个尚未初始化的连接。 */
    public AppServerConnection(
            JsonMapper jsonMapper,
            JsonLineWriter output,
            AppServerBackend backend,
            String serverVersion
    ) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
        this.output = Objects.requireNonNull(output, "output 不能为空");
        this.backend = Objects.requireNonNull(backend, "backend 不能为空");
        this.serverVersion = Objects.requireNonNull(serverVersion, "serverVersion 不能为空");
    }

    /** 解析并处理一条完整 JSON-RPC 消息。 */
    public void handleLine(String line) {
        if (line == null || line.isBlank()) {
            return;
        }
        JsonNode message;
        try {
            message = jsonMapper.readTree(line);
        } catch (JacksonException malformed) {
            sendError(null, -32700, "JSON 解析失败");
            return;
        }
        if (!message.isObject()) {
            sendError(null, -32600, "JSON-RPC 消息必须是对象");
            return;
        }
        JsonNode methodNode = message.get("method");
        if (methodNode == null) {
            handleServerRequestResponse(message);
            return;
        }
        JsonNode id = message.get("id");
        String method = methodNode.asString();
        if (id == null) {
            try {
                handleNotification(method);
            } catch (RuntimeException notificationFailure) {
                // JSON-RPC Notification 没有请求 ID，因此服务端不能发送错误响应。
                // 这里只记录安全的异常类型并丢弃单条通知，不能让畸形通知结束整个 stdio 会话。
                LOGGER.error(
                        "infinity.agent.app_server.notification_rejected",
                        AgentLogContext.empty(),
                        notificationFailure
                );
            }
            return;
        }
        handleRequest(id, method, message.get("params"));
    }

    /** 处理带 ID 的客户端请求并稳定映射异常。 */
    private void handleRequest(JsonNode id, String method, JsonNode params) {
        try {
            requireMethodAllowed(method);
            Object result = switch (method) {
                case "initialize" -> initialize(decode(params, InitializeParams.class));
                case "model/list" -> new ModelListResult(backend.listModels(), null);
                case "thread/start" -> backend.startThread(
                        decode(params, ThreadStartParams.class)
                );
                case "thread/read" -> readThread(decode(params, ThreadReadParams.class));
                case "thread/list" -> backend.listThreads(
                        decode(params, ThreadListParams.class).limit()
                );
                case "thread/subscribe" -> subscribe(
                        decode(params, ThreadSubscriptionParams.class)
                );
                case "thread/unsubscribe" -> unsubscribe(
                        decode(params, ThreadSubscriptionParams.class)
                );
                case "turn/start" -> backend.startTurn(decode(params, TurnStartParams.class));
                case "turn/steer" -> backend.steerTurn(decode(params, TurnSteerParams.class));
                case "turn/interrupt" -> backend.interruptTurn(
                        decode(params, TurnInterruptParams.class)
                );
                default -> throw new AppServerException(-32601, "未知方法: " + method);
            };
            sendResult(id, result);
        } catch (AppServerException protocolFailure) {
            sendError(id, protocolFailure.code(), protocolFailure.getMessage());
        } catch (IllegalArgumentException invalidParams) {
            sendError(id, -32602, invalidParams.getMessage());
        } catch (RuntimeException applicationFailure) {
            LOGGER.error(
                    "infinity.agent.app_server.request_failed",
                    requestContext(params),
                    applicationFailure
            );
            sendError(id, -32000, "请求执行失败");
        }
    }

    /** 处理无 ID 生命周期通知。 */
    private void handleNotification(String method) {
        if ("initialized".equals(method)) {
            if (!state.compareAndSet(ConnectionState.INITIALIZE_RESPONDED,
                    ConnectionState.READY)) {
                throw new AppServerException(-32002, "连接初始化顺序不正确");
            }
            LOGGER.info(
                    "infinity.agent.app_server.initialized",
                    AgentLogContext.empty(),
                    "protocolVersion=2"
            );
            return;
        }
        if ("shutdown".equals(method)) {
            shutdownRequested.set(true);
            return;
        }
        if (state.get() != ConnectionState.READY) {
            throw new AppServerException(-32002, "连接尚未完成 initialized");
        }
    }

    /** 完成首次握手，但在收到 initialized 前仍拒绝业务请求。 */
    private InitializeResult initialize(InitializeParams params) {
        Objects.requireNonNull(params, "params 不能为空");
        if (!state.compareAndSet(ConnectionState.NEW, ConnectionState.INITIALIZE_RESPONDED)) {
            throw new AppServerException(-32002, "连接已经初始化");
        }
        return new InitializeResult(
                serverVersion,
                2,
                platformFamily(),
                List.of(
                        "thread",
                        "turn",
                        "modelCatalog",
                        "steer",
                        "interrupt",
                        "itemNotifications",
                        "modelTextDelta",
                        "approval"
                )
        );
    }

    /** 把宿主操作系统名称归一化为客户端可稳定判断的平台族。 */
    private static String platformFamily() {
        String osName = System.getProperty("os.name", "unknown").toLowerCase(Locale.ROOT);
        if (osName.contains("win")) {
            return "windows";
        }
        if (osName.contains("mac")) {
            return "macos";
        }
        if (osName.contains("linux")) {
            return "linux";
        }
        return "unknown";
    }

    /** 读取 Thread 摘要和一个有界 Item 页面。 */
    private ThreadReadResult readThread(ThreadReadParams params) {
        List<AgentItemView> items = params.afterSequence() == 0
                ? backend.listRecentItems(params.threadId(), 500)
                : backend.listItems(params.threadId(), params.afterSequence(), 500);
        return new ThreadReadResult(
                backend.readThread(params.threadId()),
                backend.listTurns(params.threadId(), 200),
                items
        );
    }

    /** 建立订阅并立即从客户端游标回放已提交 Item。 */
    private Map<String, Object> subscribe(ThreadSubscriptionParams params) {
        backend.readThread(params.threadId());
        subscriptions.put(params.threadId(), params.afterSequence());
        publishCommittedItems(params.threadId());
        replayPendingApprovalRequests(params.threadId());
        return Map.of("subscribed", true, "threadId", params.threadId());
    }

    /**
     * 重放当前 Thread 最近仍未决定的审批请求。
     *
     * <p>审批属于服务端主动请求，不能只依赖首次产生审批时的 Item 唤醒。客户端断线后通常
     * 会从最后一个 sequence 继续订阅，审批 Item 已经位于该游标之前；因此订阅建立时必须
     * 从最近持久化 Item 恢复待处理请求。任务进入 WAITING_APPROVAL 后不会继续追加普通
     * 执行 Item，最近页面能够稳定包含该审批边界。</p>
     */
    private void replayPendingApprovalRequests(UUID threadId) {
        for (AgentItemView item : backend.listRecentItems(threadId, 500)) {
            publishApprovalRequest(item);
        }
    }

    /** 移除订阅；后续模型 delta 和持久化 Item 不再写入该连接。 */
    private Map<String, Object> unsubscribe(ThreadSubscriptionParams params) {
        subscriptions.remove(params.threadId());
        return Map.of("subscribed", false, "threadId", params.threadId());
    }

    /** 由 Outbox 唤醒连接，按持久化游标发布权威 Item。 */
    public void signalThread(UUID threadId) {
        if (threadId != null && subscriptions.containsKey(threadId)
                && state.get() == ConnectionState.READY) {
            publishCommittedItems(threadId);
        }
    }

    /** 分页发布本次唤醒时已经提交的 Item，并保持每个 Thread 的 sequence 单调递增。 */
    private void publishCommittedItems(UUID threadId) {
        long cursor = subscriptions.getOrDefault(threadId, -1L);
        if (cursor < 0) {
            return;
        }
        int published = 0;
        while (published < MAX_ITEMS_PER_SIGNAL) {
            List<AgentItemView> page = backend.listItems(
                    threadId,
                    cursor,
                    Math.min(ITEM_PAGE_SIZE, MAX_ITEMS_PER_SIGNAL - published)
            );
            if (page.isEmpty()) {
                return;
            }
            for (AgentItemView item : page) {
                sendNotification("item/completed", item, true);
                cursor = item.sequence();
                subscriptions.computeIfPresent(threadId,
                        (ignored, previous) -> Math.max(previous, item.sequence()));
                publishApprovalRequest(item);
                published++;
            }
            if (page.size() < ITEM_PAGE_SIZE) {
                return;
            }
        }
        // 极长历史不在一个唤醒回调中无限占用线程；客户端可以带最后游标重新读取。
        sendNotification(
                "thread/resyncRequired",
                Map.of("threadId", threadId, "afterSequence", cursor),
                true
        );
    }

    /** 把持久化审批 Item 提升为服务端主动 JSON-RPC 请求。 */
    private void publishApprovalRequest(AgentItemView item) {
        if (!"APPROVAL_REQUESTED".equals(item.type())) {
            return;
        }
        UUID requestId = approvalRequestId(item.payload()).orElse(null);
        if (requestId == null || approvalRequestIds.containsKey(requestId)) {
            return;
        }
        Optional<ApprovalView> approval = backend.findApproval(requestId);
        if (approval.isEmpty()) {
            return;
        }
        String serverRequestId = "approval:" + requestId + ":" + UUID.randomUUID();
        ApprovalView view = approval.get();
        PendingApproval pending = new PendingApproval(
                requestId,
                view.taskAttempt(),
                view.threadId(),
                view.turnId(),
                view.taskId()
        );
        pendingApprovals.put(serverRequestId, pending);
        approvalRequestIds.put(requestId, serverRequestId);
        sendServerRequest(serverRequestId, "item/commandExecution/requestApproval", view);
    }

    /** 从脱敏 Item 载荷读取审批标识；畸形载荷只影响 UI，不改变审批事实。 */
    private Optional<UUID> approvalRequestId(String payload) {
        try {
            JsonNode node = jsonMapper.readTree(payload);
            JsonNode value = node.get("approvalRequestId");
            return value == null ? Optional.empty() : Optional.of(UUID.fromString(value.asString()));
        } catch (JacksonException | IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    /** 处理客户端对服务端审批请求的 JSON-RPC 响应。 */
    private void handleServerRequestResponse(JsonNode message) {
        JsonNode idNode = message.get("id");
        if (idNode == null) {
            return;
        }
        String id = idNode.asString();
        PendingApproval pending = pendingApprovals.remove(id);
        if (pending == null) {
            return;
        }
        approvalRequestIds.remove(pending.requestId(), id);
        JsonNode error = message.get("error");
        if (error != null) {
            // 客户端页面关闭或显式拒绝回答时保持任务 WAITING_APPROVAL，重连后可以再次呈现。
            sendNotification(
                    "serverRequest/resolved",
                    Map.of("requestId", id, "resolved", false),
                    true
            );
            return;
        }
        try {
            ApprovalDecisionParams decision = decode(
                    message.get("result"),
                    ApprovalDecisionParams.class
            );
            Object result = backend.decideApproval(
                    pending.requestId(),
                    pending.taskAttempt(),
                    decision
            );
            sendNotification(
                    "serverRequest/resolved",
                    Map.of("requestId", id, "resolved", true, "decision", result),
                    true
            );
        } catch (RuntimeException decisionFailure) {
            LOGGER.error(
                    "infinity.agent.app_server.approval_failed",
                    AgentLogContext.task(
                            pending.threadId(),
                            pending.turnId(),
                            pending.taskId()
                    ),
                    decisionFailure
            );
            sendNotification(
                    "serverRequest/resolved",
                    Map.of("requestId", id, "resolved", false),
                    true
            );
        }
    }

    /** 只把已订阅 Thread 的模型文本增量投影给当前连接。 */
    @Override
    public void onEvent(ModelStreamEvent event) {
        if (!(event instanceof ModelTextDelta textDelta)
                || !subscriptions.containsKey(textDelta.context().threadId())
                || state.get() != ConnectionState.READY) {
            return;
        }
        ModelDeltaView view = new ModelDeltaView(
                textDelta.context().threadId(),
                textDelta.context().turnId(),
                textDelta.context().taskId(),
                textDelta.context().stepId(),
                textDelta.context().modelAttempt(),
                textDelta.sequence(),
                textDelta.outputIndex(),
                textDelta.contentIndex(),
                textDelta.delta()
        );
        // delta 不是恢复事实；慢客户端丢失 delta 后仍会收到最终 MODEL_TEXT Item。
        sendNotification("item/agentMessage/delta", view, false);
    }

    /** 检查请求是否符合初始化状态机。 */
    private void requireMethodAllowed(String method) {
        ConnectionState current = state.get();
        if (current == ConnectionState.CLOSED) {
            throw new AppServerException(-32003, "连接已经关闭");
        }
        if (current == ConnectionState.NEW && PRE_INITIALIZE_METHODS.contains(method)) {
            return;
        }
        if (current != ConnectionState.READY) {
            throw new AppServerException(-32002, "连接尚未完成初始化");
        }
    }

    /** 把 params 转换为稳定协议记录。 */
    private <T> T decode(JsonNode params, Class<T> type) {
        if (params == null || params.isNull()) {
            throw new IllegalArgumentException("params 不能为空");
        }
        try {
            return jsonMapper.treeToValue(params, type);
        } catch (JacksonException mappingFailure) {
            throw new IllegalArgumentException("params 不符合 " + type.getSimpleName());
        }
    }

    /** 从请求参数提取可选关联标识；畸形标识只导致该字段缺失，不影响原始错误映射。 */
    private static AgentLogContext requestContext(JsonNode params) {
        if (params == null || !params.isObject()) {
            return AgentLogContext.empty();
        }
        UUID threadId = optionalUuid(params.get("threadId"));
        UUID turnId = optionalUuid(params.get("turnId"));
        UUID taskId = optionalUuid(params.get("taskId"));
        return new AgentLogContext(null, threadId, turnId, taskId, null, null);
    }

    /** 安全解析一个可选 UUID 日志字段。 */
    private static UUID optionalUuid(JsonNode value) {
        if (value == null || !value.isString()) {
            return null;
        }
        try {
            return UUID.fromString(value.asString());
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    /** 发送成功响应。 */
    private void sendResult(JsonNode id, Object result) {
        LinkedHashMap<String, Object> response = new LinkedHashMap<>();
        response.put("id", id);
        response.put("result", result);
        output.sendReliable(serialize(response));
    }

    /** 发送客户端安全错误。 */
    private void sendError(JsonNode id, int code, String message) {
        LinkedHashMap<String, Object> response = new LinkedHashMap<>();
        response.put("id", id);
        response.put("error", Map.of("code", code, "message", message));
        output.sendReliable(serialize(response));
    }

    /** 发送服务端主动请求并等待后续客户端响应。 */
    private void sendServerRequest(String id, String method, Object params) {
        output.sendReliable(serialize(Map.of("id", id, "method", method, "params", params)));
    }

    /** 按事件可靠性选择有界队列写入策略。 */
    private void sendNotification(String method, Object params, boolean reliable) {
        String line = serialize(Map.of("method", method, "params", params));
        if (reliable) {
            output.sendReliable(line);
        } else {
            output.sendBestEffort(line);
        }
    }

    /** 序列化协议对象；序列化失败属于服务端编程错误。 */
    private String serialize(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException serializationFailure) {
            throw new IllegalStateException("App Server 响应序列化失败", serializationFailure);
        }
    }

    /** 返回客户端是否请求关闭整个 stdio 会话。 */
    public boolean shutdownRequested() {
        return shutdownRequested.get();
    }

    /** 释放订阅、审批关联和输出线程。 */
    @Override
    public void close() {
        if (state.getAndSet(ConnectionState.CLOSED) == ConnectionState.CLOSED) {
            return;
        }
        subscriptions.clear();
        pendingApprovals.clear();
        approvalRequestIds.clear();
        output.close();
    }

    /** 描述单连接初始化生命周期。 */
    private enum ConnectionState {
        /** 尚未收到 initialize。 */
        NEW,
        /** 已响应 initialize，等待 initialized 通知。 */
        INITIALIZE_RESPONDED,
        /** 可以处理业务请求。 */
        READY,
        /** 连接资源已经释放。 */
        CLOSED
    }

    /** 保存服务端审批请求与任务执行代次的关联。 */
    private record PendingApproval(
            UUID requestId,
            int taskAttempt,
            UUID threadId,
            UUID turnId,
            UUID taskId
    ) {
        /** 校验审批关联。 */
        private PendingApproval {
            Objects.requireNonNull(requestId, "requestId 不能为空");
            Objects.requireNonNull(threadId, "threadId 不能为空");
            Objects.requireNonNull(turnId, "turnId 不能为空");
            Objects.requireNonNull(taskId, "taskId 不能为空");
            if (taskAttempt < 1) {
                throw new IllegalArgumentException("taskAttempt 必须为正数");
            }
        }
    }
}
