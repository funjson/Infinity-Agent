package dev.infinityagent.collaboration;

import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.catalog.AgentToolSource;
import dev.infinityagent.tool.catalog.ToolCatalogMetadata;
import dev.infinityagent.tool.catalog.ToolExposure;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 向模型公开 Codex 多代理 v2 的六个协作工具。
 *
 * <p>所有动作都经过普通 Tool Runtime、持久化账本和任务取消边界。工具内部使用同步
 * 调用，不再叠加 CompletableFuture；子代理本身由已有 Agent Runtime 异步调度。</p>
 */
public final class CollaborationToolSource implements AgentToolSource {
    private final List<AgentTool> tools;

    /**
     * 创建协作工具来源并复用同一个根树控制面和 JSON 编解码器。
     *
     * @param control 根树控制面
     * @param codec JSON 编解码器
     */
    public CollaborationToolSource(AgentControl control, CollaborationToolCodec codec) {
        Objects.requireNonNull(control, "control 不能为空");
        Objects.requireNonNull(codec, "codec 不能为空");
        this.tools = List.of(
                new ControlTool(Action.SPAWN_AGENT, control, codec),
                new ControlTool(Action.SEND_MESSAGE, control, codec),
                new ControlTool(Action.FOLLOWUP_TASK, control, codec),
                new ControlTool(Action.WAIT_AGENT, control, codec),
                new ControlTool(Action.LIST_AGENTS, control, codec),
                new ControlTool(Action.INTERRUPT_AGENT, control, codec)
        );
    }

    /**
     * 返回固定协作工具快照。
     */
    @Override
    public Collection<? extends AgentTool> loadTools() {
        return tools;
    }

    /**
     * 定义六个工具的稳定名称、说明和参数结构。
     */
    private enum Action {
        /** 创建继承受控历史的完整子代理。 */
        SPAWN_AGENT(
                "spawn_agent",
                "创建一个边界清晰、可独立执行的子代理任务。",
                """
                {"type":"object","properties":{"task_name":{"type":"string"},\
                "message":{"type":"string"},"fork_turns":{"type":"string"}},\
                "required":["task_name","message"],"additionalProperties":false}
                """
        ),
        /** 排入 Mailbox，但不启动空闲 Agent。 */
        SEND_MESSAGE(
                "send_message",
                "向现有子代理发送消息；不会主动启动新的 Turn。",
                """
                {"type":"object","properties":{"target":{"type":"string"},\
                "message":{"type":"string"},"message_id":{"type":"string"}},\
                "required":["target","message"],"additionalProperties":false}
                """
        ),
        /** 空闲时启动 Turn，活动时在安全点投递。 */
        FOLLOWUP_TASK(
                "followup_task",
                "向现有子代理追加后续任务，并在空闲时启动新的 Turn。",
                """
                {"type":"object","properties":{"target":{"type":"string"},\
                "message":{"type":"string"},"message_id":{"type":"string"}},\
                "required":["target","message"],"additionalProperties":false}
                """
        ),
        /** 等待 Mailbox 更新而不返回正文。 */
        WAIT_AGENT(
                "wait_agent",
                "等待当前 Agent 的 Mailbox 更新或超时，返回紧凑更新摘要。",
                """
                {"type":"object","properties":{"after_cursor":{"type":"integer","minimum":0},\
                "timeout_ms":{"type":"integer","minimum":1,"maximum":3600000}},\
                "additionalProperties":false}
                """
        ),
        /** 查询根树子代理状态。 */
        LIST_AGENTS(
                "list_agents",
                "列出当前根 Agent 树中的子代理，可按规范任务路径前缀过滤。",
                """
                {"type":"object","properties":{"path_prefix":{"type":"string"}},\
                "additionalProperties":false}
                """
        ),
        /** 中断目标当前 Turn，保留 Agent。 */
        INTERRUPT_AGENT(
                "interrupt_agent",
                "中断目标子代理当前 Turn；子代理身份仍可接收后续任务。",
                """
                {"type":"object","properties":{"target":{"type":"string"}},\
                "required":["target"],"additionalProperties":false}
                """
        );

        private final String toolName;
        private final String description;
        private final String schema;

        /**
         * 保存一个协作动作的模型契约。
         */
        Action(String toolName, String description, String schema) {
            this.toolName = toolName;
            this.description = description;
            this.schema = schema;
        }
    }

    /**
     * 通过一个参数化工具实现六个薄协议入口，避免重复的类层级和执行模板。
     */
    private static final class ControlTool implements AgentTool {
        private final Action action;
        private final AgentControl control;
        private final CollaborationToolCodec codec;
        private final ToolDefinition definition;

        /**
         * 创建指定动作的工具适配器。
         */
        private ControlTool(
                Action action,
                AgentControl control,
                CollaborationToolCodec codec
        ) {
            this.action = action;
            this.control = control;
            this.codec = codec;
            this.definition = new ToolDefinition(
                    action.toolName,
                    action.description,
                    action.schema,
                    ToolSideEffect.RUNTIME_STATE_WRITE,
                    ToolRisk.LOW,
                    ToolParallelism.PARALLEL_SAFE,
                    action == Action.SPAWN_AGENT
                            ? ToolIdempotency.NON_IDEMPOTENT
                            : ToolIdempotency.RETRYABLE_WITH_KEY,
                    action == Action.WAIT_AGENT ? Duration.ofHours(1) : Duration.ofMinutes(1)
            );
        }

        /**
         * 返回稳定工具定义。
         */
        @Override
        public ToolDefinition definition() {
            return definition;
        }

        /**
         * 把协作工具放入独立命名空间并直接公开。
         */
        @Override
        public ToolCatalogMetadata catalogMetadata() {
            return new ToolCatalogMetadata(
                    "collaboration",
                    ToolExposure.DIRECT,
                    List.of("subagent", "mailbox", "delegate", "review")
            );
        }

        /**
         * 解析模型参数并同步调用根树控制面。
         */
        @Override
        public ToolResult execute(ToolCall call, ToolContext context) {
            try {
                Map<String, Object> arguments = codec.decode(call.argumentsJson());
                Object result = switch (action) {
                    case SPAWN_AGENT -> spawn(context, arguments);
                    case SEND_MESSAGE -> message(context, arguments, false);
                    case FOLLOWUP_TASK -> message(context, arguments, true);
                    case WAIT_AGENT -> waitForAgent(context, arguments);
                    case LIST_AGENTS -> listAgents(context, arguments);
                    case INTERRUPT_AGENT -> interrupt(context, arguments);
                };
                return ToolResult.success(call.callId(), codec.encode(result));
            } catch (IllegalArgumentException | IllegalStateException failure) {
                return ToolResult.modelVisibleFailure(
                        call.callId(),
                        "COLLABORATION_REQUEST_REJECTED",
                        failure.getMessage()
                );
            }
        }

        /**
         * 执行 spawn_agent 并返回公开身份和规范任务路径。
         */
        private Object spawn(ToolContext context, Map<String, Object> arguments) {
            String forkText = optionalText(arguments, "fork_turns", "none");
            HistoryFork fork = parseFork(forkText);
            SubagentNode child = control.spawn(
                    context.threadId(),
                    requiredText(arguments, "task_name"),
                    requiredText(arguments, "message"),
                    fork,
                    context.cancellationSignal()
            );
            return Map.of(
                    "agent_id", child.threadId().toString(),
                    "task_path", child.canonicalPath(),
                    "status", child.status().name()
            );
        }

        /**
         * 执行 send_message 或 followup_task。
         */
        private Object message(
                ToolContext context,
                Map<String, Object> arguments,
                boolean followup
        ) {
            UUID messageId = optionalUuid(arguments.get("message_id"));
            MailboxEntry entry = followup
                    ? control.followupTask(
                            context.threadId(),
                            requiredText(arguments, "target"),
                            messageId,
                            requiredText(arguments, "message")
                    )
                    : control.sendMessage(
                            context.threadId(),
                            requiredText(arguments, "target"),
                            messageId,
                            requiredText(arguments, "message")
                    );
            return Map.of("mailbox_cursor", entry.sequence(), "kind", entry.kind().name());
        }

        /**
         * 执行 wait_agent，并只返回更新类型和数量。
         */
        private Object waitForAgent(ToolContext context, Map<String, Object> arguments) {
            long after = optionalLong(arguments, "after_cursor", 0L);
            long timeoutMillis = optionalLong(arguments, "timeout_ms", 30_000L);
            return control.waitForUpdates(
                    context.threadId(),
                    after,
                    Duration.ofMillis(timeoutMillis),
                    context.cancellationSignal()
            );
        }

        /**
         * 执行 list_agents 并返回不含任务正文的状态摘要。
         */
        private Object listAgents(ToolContext context, Map<String, Object> arguments) {
            return control.list(
                    context.threadId(),
                    optionalText(arguments, "path_prefix", "")
            ).stream().map(node -> Map.of(
                    "agent_id", node.threadId().toString(),
                    "task_path", node.canonicalPath(),
                    "status", node.status().name()
            )).toList();
        }

        /**
         * 执行 interrupt_agent。
         */
        private Object interrupt(ToolContext context, Map<String, Object> arguments) {
            return Map.of(
                    "interrupted",
                    control.interrupt(context.threadId(), requiredText(arguments, "target"))
            );
        }

        /**
         * 把 none、all 或正整数解析为历史继承范围。
         */
        private static HistoryFork parseFork(String value) {
            return switch (value) {
                case "none" -> HistoryFork.none();
                case "all" -> new HistoryFork(HistoryFork.Mode.ALL, 0);
                default -> {
                    try {
                        yield new HistoryFork(
                                HistoryFork.Mode.LAST_N_TURNS,
                                Integer.parseInt(value)
                        );
                    } catch (NumberFormatException failure) {
                        throw new IllegalArgumentException("fork_turns 必须为 none、all 或正整数");
                    }
                }
            };
        }

        /**
         * 读取必填非空文本参数。
         */
        private static String requiredText(Map<String, Object> values, String name) {
            String value = optionalText(values, name, "");
            if (value.isEmpty()) {
                throw new IllegalArgumentException("缺少工具参数：" + name);
            }
            return value;
        }

        /**
         * 读取可选文本参数。
         */
        private static String optionalText(
                Map<String, Object> values,
                String name,
                String fallback
        ) {
            Object raw = values.get(name);
            return raw == null ? fallback : raw.toString().strip();
        }

        /**
         * 读取可选整数参数。
         */
        private static long optionalLong(
                Map<String, Object> values,
                String name,
                long fallback
        ) {
            Object raw = values.get(name);
            if (raw == null) {
                return fallback;
            }
            if (raw instanceof Number number) {
                return number.longValue();
            }
            try {
                return Long.parseLong(raw.toString());
            } catch (NumberFormatException failure) {
                throw new IllegalArgumentException("工具参数必须为整数：" + name);
            }
        }

        /**
         * 解析可选幂等消息标识；为空时由控制面生成。
         */
        private static UUID optionalUuid(Object value) {
            if (value == null || value.toString().isBlank()) {
                return UUID.randomUUID();
            }
            try {
                return UUID.fromString(value.toString());
            } catch (IllegalArgumentException failure) {
                throw new IllegalArgumentException("message_id 不是合法 UUID");
            }
        }
    }
}
