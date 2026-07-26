package dev.infinityagent.mcp;

import io.modelcontextprotocol.client.McpSyncClient;

import java.util.Objects;

/**
 * 保存稳定服务器标识与已初始化 MCP 同步客户端。
 *
 * @param serverId 服务器命名空间
 * @param client 已初始化客户端
 */
public record McpServerConnection(String serverId, McpSyncClient client) {
    /** 校验服务器标识和客户端。 */
    public McpServerConnection {
        serverId = Objects.requireNonNull(serverId, "serverId 不能为空").strip();
        Objects.requireNonNull(client, "client 不能为空");
        if (serverId.isEmpty() || !serverId.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("serverId 只能包含字母、数字、下划线和短横线");
        }
    }
}
