package dev.infinityagent.mcp;

import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.catalog.AgentToolSource;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * 分页发现多个 MCP Server 的工具并管理客户端生命周期。
 */
public final class McpToolSource implements AgentToolSource, AutoCloseable {
    private final List<McpServerConnection> connections;
    private final McpJsonCodec codec;
    private final McpToolPolicyResolver policyResolver;

    /** 创建 MCP 工具来源。 */
    public McpToolSource(
            List<McpServerConnection> connections,
            McpJsonCodec codec,
            McpToolPolicyResolver policyResolver
    ) {
        this.connections = List.copyOf(
                Objects.requireNonNull(connections, "connections 不能为空")
        );
        this.codec = Objects.requireNonNull(codec, "codec 不能为空");
        this.policyResolver = Objects.requireNonNull(
                policyResolver,
                "policyResolver 不能为空"
        );
    }

    /** 遍历 tools/list 分页并创建延迟工具适配器。 */
    @Override
    public Collection<? extends AgentTool> loadTools() {
        List<AgentTool> result = new ArrayList<>();
        for (McpServerConnection connection : connections) {
            String cursor = null;
            do {
                McpSchema.ListToolsResult page = cursor == null
                        ? connection.client().listTools()
                        : connection.client().listTools(cursor);
                for (McpSchema.Tool tool : page.tools()) {
                    result.add(new McpAgentTool(
                            connection.serverId(),
                            connection.client(),
                            tool,
                            codec,
                            policyResolver.resolve(connection.serverId(), tool)
                    ));
                }
                cursor = page.nextCursor();
            } while (cursor != null && !cursor.isBlank());
        }
        return List.copyOf(result);
    }

    /** 优雅关闭所有 MCP 客户端连接。 */
    @Override
    public void close() {
        for (McpServerConnection connection : connections) {
            connection.client().closeGracefully();
        }
    }
}
