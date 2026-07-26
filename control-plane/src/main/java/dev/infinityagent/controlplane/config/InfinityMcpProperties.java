package dev.infinityagent.controlplane.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 保存显式登记的 MCP Streamable HTTP Server 配置。
 */
@ConfigurationProperties("infinity.agent.mcp")
public class InfinityMcpProperties {
    private boolean enabled;
    private Map<String, Server> servers = new LinkedHashMap<>();

    /** 返回是否启用 MCP 客户端。 */
    public boolean isEnabled() {
        return enabled;
    }

    /** 设置是否启用 MCP 客户端。 */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** 返回服务器配置。 */
    public Map<String, Server> getServers() {
        return servers;
    }

    /** 设置服务器配置。 */
    public void setServers(Map<String, Server> servers) {
        this.servers = new LinkedHashMap<>(servers);
    }

    /**
     * 保存单个 MCP Server 的连接参数。
     */
    public static class Server {
        private String baseUrl;
        private String endpoint = "/mcp";
        private String bearerToken = "";
        private Duration connectTimeout = Duration.ofSeconds(10);
        private Duration requestTimeout = Duration.ofMinutes(2);

        /** 返回服务器基础 URL。 */
        public String getBaseUrl() {
            return baseUrl;
        }

        /** 设置服务器基础 URL。 */
        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        /** 返回 Streamable HTTP endpoint。 */
        public String getEndpoint() {
            return endpoint;
        }

        /** 设置 Streamable HTTP endpoint。 */
        public void setEndpoint(String endpoint) {
            this.endpoint = endpoint;
        }

        /** 返回可选 Bearer Token。 */
        public String getBearerToken() {
            return bearerToken;
        }

        /** 设置可选 Bearer Token。 */
        public void setBearerToken(String bearerToken) {
            this.bearerToken = bearerToken;
        }

        /** 返回连接超时。 */
        public Duration getConnectTimeout() {
            return connectTimeout;
        }

        /** 设置连接超时。 */
        public void setConnectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        /** 返回 MCP 请求超时。 */
        public Duration getRequestTimeout() {
            return requestTimeout;
        }

        /** 设置 MCP 请求超时。 */
        public void setRequestTimeout(Duration requestTimeout) {
            this.requestTimeout = requestTimeout;
        }
    }
}
