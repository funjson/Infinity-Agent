package dev.infinityagent.controlplane.config;

import dev.infinityagent.model.openai.config.OpenAiProviderConfig;
import dev.infinityagent.model.protocol.ModelProtocol;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;

/**
 * 绑定 Infinity Agent 模型供应商路由配置。
 *
 * @param providers 供应商标识到连接配置的映射
 */
@ConfigurationProperties("infinity.agent.models")
public record InfinityModelProperties(Map<String, ProviderProperties> providers) {

    /**
     * 返回永不为 {@code null} 的供应商配置映射。
     *
     * @return 不可变供应商配置映射
     */
    public Map<String, ProviderProperties> safeProviders() {
        if (providers == null || providers.isEmpty()) {
            return Collections.emptyMap();
        }
        return Map.copyOf(providers);
    }

    /**
     * 描述一个可选启用的 OpenAI 兼容供应商。
     *
     * @param enabled 是否启用该供应商
     * @param protocol 供应商线协议
     * @param baseUrl 请求基础地址
     * @param apiKey 环境变量注入的访问凭证
     * @param timeout 单次请求超时
     * @param strictToolSchema 是否启用严格工具参数结构
     */
    public record ProviderProperties(
            Boolean enabled,
            ModelProtocol protocol,
            String baseUrl,
            String apiKey,
            Duration timeout,
            Boolean strictToolSchema
    ) {
        /**
         * 判断供应商是否显式启用。
         *
         * @return 启用时为 {@code true}
         */
        public boolean isEnabled() {
            return Boolean.TRUE.equals(enabled);
        }

        /**
         * 把已绑定配置转换为模型模块使用的不可变供应商配置。
         *
         * @param providerId 供应商标识
         * @return 已校验供应商配置
         */
        public OpenAiProviderConfig toConfig(String providerId) {
            if (!isEnabled()) {
                throw new IllegalStateException("未启用的供应商不能创建客户端：" + providerId);
            }
            return new OpenAiProviderConfig(
                    providerId,
                    Objects.requireNonNull(protocol, "protocol 不能为空"),
                    baseUrl,
                    apiKey,
                    timeout == null ? Duration.ofMinutes(2) : timeout,
                    Boolean.TRUE.equals(strictToolSchema)
            );
        }
    }
}
