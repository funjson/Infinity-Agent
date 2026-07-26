package dev.infinityagent.controlplane.config;

import dev.infinityagent.controlplane.mcp.JacksonMcpJsonCodec;
import dev.infinityagent.mcp.McpJsonCodec;
import dev.infinityagent.mcp.McpServerConnection;
import dev.infinityagent.mcp.McpToolPolicyResolver;
import dev.infinityagent.mcp.McpToolSource;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;

/**
 * 使用官方 MCP Java SDK 组装显式登记的 Streamable HTTP 客户端。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InfinityMcpProperties.class)
@ConditionalOnProperty(
        prefix = "infinity.agent.mcp",
        name = "enabled",
        havingValue = "true"
)
public class McpConfiguration {

    /** 创建 MCP 与内部工具协议之间的 JSON 编解码器。 */
    @Bean
    McpJsonCodec mcpJsonCodec(JsonMapper jsonMapper) {
        return new JacksonMcpJsonCodec(jsonMapper);
    }

    /**
     * 在部署方没有提供精确工具契约时注册失败关闭的保守策略。
     *
     * <p>远端 annotations 不能自动降低风险；生产部署可以按 serverId/toolName 提供
     * 自定义 Resolver，但只能由管理员配置，不能由 MCP Server 自己授权。</p>
     */
    @Bean
    @ConditionalOnMissingBean(McpToolPolicyResolver.class)
    McpToolPolicyResolver mcpToolPolicyResolver() {
        return McpToolPolicyResolver.conservative();
    }

    /**
     * 初始化全部已登记客户端并创建可关闭的 MCP 工具来源。
     *
     * <p>客户端不声明 roots、sampling 或 elicitation 能力，避免远端 Server 反向获得
     * 本地文件或模型访问权。Bearer Token 只写入 HTTP Header，不进入日志和工具目录。</p>
     */
    @Bean(destroyMethod = "close")
    McpToolSource mcpToolSource(
            InfinityMcpProperties properties,
            McpJsonCodec codec,
            McpToolPolicyResolver policyResolver
    ) {
        List<McpServerConnection> connections = new ArrayList<>();
        properties.getServers().forEach((serverId, server) -> {
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder();
            if (server.getBearerToken() != null && !server.getBearerToken().isBlank()) {
                requestBuilder.header(
                        "Authorization",
                        "Bearer " + server.getBearerToken().strip()
                );
            }
            var transport = HttpClientStreamableHttpTransport
                    .builder(server.getBaseUrl())
                    .endpoint(server.getEndpoint())
                    .connectTimeout(server.getConnectTimeout())
                    .requestBuilder(requestBuilder)
                    .build();
            McpSyncClient client = McpClient.sync(transport)
                    .requestTimeout(server.getRequestTimeout())
                    .build();
            client.initialize();
            connections.add(new McpServerConnection(serverId, client));
        });
        return new McpToolSource(
                connections,
                codec,
                policyResolver
        );
    }
}
