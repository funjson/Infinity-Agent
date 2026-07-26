package dev.infinityagent.mcp;

import io.modelcontextprotocol.spec.McpSchema;

/**
 * 解析管理员配置的 MCP 工具安全契约。
 */
@FunctionalInterface
public interface McpToolPolicyResolver {
    /** 返回内部强制策略；不得只依据远端 ToolAnnotations 放宽权限。 */
    McpToolPolicy resolve(String serverId, McpSchema.Tool remoteTool);

    /** 返回所有远端工具都按高风险外部写入处理的默认实现。 */
    static McpToolPolicyResolver conservative() {
        return (serverId, remoteTool) -> McpToolPolicy.conservative();
    }
}
