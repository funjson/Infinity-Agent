package dev.infinityagent.controlplane.config;

import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.fake.gateway.DeterministicModelGateway;
import dev.infinityagent.model.openai.client.OpenAiClientFactory;
import dev.infinityagent.model.openai.config.OpenAiProviderConfig;
import dev.infinityagent.model.openai.gateway.OpenAiChatCompletionsModelGateway;
import dev.infinityagent.model.openai.gateway.OpenAiResponsesModelGateway;
import dev.infinityagent.model.openai.gateway.RoutingModelGateway;
import dev.infinityagent.model.openai.mapping.OpenAiJsonCodec;
import dev.infinityagent.model.protocol.ModelProtocol;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 组装 Fake、Responses 和 Chat Completions 模型网关路由。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InfinityModelProperties.class)
public class ModelGatewayConfiguration {

    /**
     * 创建可复用并在容器关闭时统一释放的 OpenAI SDK 客户端工厂。
     *
     * @return SDK 客户端工厂
     */
    @Bean(destroyMethod = "close")
    OpenAiClientFactory openAiClientFactory() {
        return new OpenAiClientFactory();
    }

    /**
     * 创建工具 JSON Schema 与 SDK 参数对象之间的转换器。
     *
     * @param jsonMapper Spring Boot 4 提供的 Jackson 3 映射器
     * @return JSON 结构转换器
     */
    @Bean
    OpenAiJsonCodec openAiJsonCodec(JsonMapper jsonMapper) {
        return new OpenAiJsonCodec(jsonMapper);
    }

    /**
     * 创建按供应商标识路由的统一模型网关。
     *
     * <p>Fake 供应商始终保留，保证没有 API Key 的开发环境仍可启动和执行确定性验收。
     * 真实供应商只有在配置中显式启用后才会创建客户端。</p>
     *
     * @param properties 模型供应商配置
     * @param clientFactory SDK 客户端工厂
     * @param jsonCodec 工具参数结构转换器
     * @return Runtime 使用的统一模型网关
     */
    @Bean
    ModelGateway modelGateway(
            InfinityModelProperties properties,
            OpenAiClientFactory clientFactory,
            OpenAiJsonCodec jsonCodec
    ) {
        Map<String, ModelGateway> gateways = new LinkedHashMap<>();
        gateways.put("fake", new DeterministicModelGateway());

        properties.safeProviders().forEach((providerId, providerProperties) -> {
            if (!providerProperties.isEnabled()) {
                return;
            }
            OpenAiProviderConfig config = providerProperties.toConfig(providerId);
            ModelGateway gateway = switch (config.protocol()) {
                case OPENAI_RESPONSES ->
                        new OpenAiResponsesModelGateway(config, clientFactory, jsonCodec);
                case OPENAI_CHAT_COMPLETIONS ->
                        new OpenAiChatCompletionsModelGateway(config, clientFactory, jsonCodec);
                case FAKE -> throw new IllegalArgumentException(
                        "真实供应商配置不能使用 FAKE 协议：" + providerId
                );
            };
            if (gateways.putIfAbsent(providerId, gateway) != null) {
                throw new IllegalArgumentException("重复的模型供应商标识：" + providerId);
            }
        });
        return new RoutingModelGateway(gateways);
    }
}
