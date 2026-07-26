package dev.infinityagent.mcp;

import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.catalog.ToolCatalogMetadata;
import dev.infinityagent.tool.catalog.ToolExposure;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 把一项远端 MCP Tool 适配为统一 AgentTool。
 */
public final class McpAgentTool implements AgentTool {
    private final String serverId;
    private final McpSyncClient client;
    private final McpSchema.Tool remoteTool;
    private final McpJsonCodec codec;
    private final ToolDefinition definition;
    private final ToolCatalogMetadata metadata;

    /** 创建延迟暴露的 MCP 工具。 */
    public McpAgentTool(
            String serverId,
            McpSyncClient client,
            McpSchema.Tool remoteTool,
            McpJsonCodec codec,
            McpToolPolicy policy
    ) {
        this.serverId = Objects.requireNonNull(serverId, "serverId 不能为空");
        this.client = Objects.requireNonNull(client, "client 不能为空");
        this.remoteTool = Objects.requireNonNull(remoteTool, "remoteTool 不能为空");
        this.codec = Objects.requireNonNull(codec, "codec 不能为空");
        Objects.requireNonNull(policy, "policy 不能为空");
        String exposedName = "mcp__" + serverId + "__" + safeName(remoteTool.name());
        this.definition = new ToolDefinition(
                exposedName,
                remoteTool.description() == null || remoteTool.description().isBlank()
                        ? "MCP 工具 " + remoteTool.name()
                        : remoteTool.description(),
                codec.encode(remoteTool.inputSchema()),
                policy.sideEffect(),
                policy.risk(),
                policy.parallelism(),
                policy.idempotency(),
                policy.timeout()
        );
        List<String> keywords = new ArrayList<>();
        keywords.add(serverId);
        keywords.add(remoteTool.name());
        // ToolAnnotations 仅作为搜索关键词提示，绝不用于降低内部风险或审批等级。
        if (remoteTool.annotations() != null && remoteTool.annotations().title() != null) {
            keywords.add(remoteTool.annotations().title());
        }
        this.metadata = new ToolCatalogMetadata(
                "mcp:" + serverId,
                ToolExposure.DEFERRED,
                keywords
        );
    }

    /** 返回经过管理员策略约束的内部工具定义。 */
    @Override
    public ToolDefinition definition() {
        return definition;
    }

    /** 返回 MCP 命名空间的延迟暴露元数据。 */
    @Override
    public ToolCatalogMetadata catalogMetadata() {
        return metadata;
    }

    /** 调用远端 tools/call，并把协议级失败与模型可见失败分开。 */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        context.cancellationSignal().throwIfCancellationRequested();
        Map<String, Object> arguments = codec.decodeArguments(call.argumentsJson());
        McpSchema.CallToolResult result = client.callTool(
                McpSchema.CallToolRequest.builder(remoteTool.name())
                        .arguments(arguments)
                        .build()
        );
        context.cancellationSignal().throwIfCancellationRequested();
        String output = codec.encode(Map.of(
                "server", serverId,
                "tool", remoteTool.name(),
                "content", result.content(),
                "structured_content", result.structuredContent() == null
                        ? Map.of() : result.structuredContent()
        ));
        if (Boolean.TRUE.equals(result.isError())) {
            return ToolResult.modelVisibleFailure(call.callId(), "MCP_TOOL_ERROR", output);
        }
        return ToolResult.success(call.callId(), output);
    }

    /** 把远端名称规范化为内部工具名允许的稳定字符集合。 */
    private static String safeName(String value) {
        String normalized = Objects.requireNonNull(value, "远端工具名称不能为空")
                .replaceAll("[^A-Za-z0-9_-]", "_");
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("远端工具名称规范化后为空");
        }
        return normalized;
    }
}
