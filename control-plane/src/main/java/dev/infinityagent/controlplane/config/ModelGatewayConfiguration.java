package dev.infinityagent.controlplane.config;

import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.model.info.ModelInfo;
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
 * 组装 Responses 和 Chat Completions 生产模型网关路由。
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
     * <p>只有在配置中显式启用的真实供应商才进入生产路由。确定性 Fake 模型属于测试夹具，
     * 不在生产控制面中注册，防止验收能力被误当成真实产品能力。</p>
     *
     * @param properties 模型供应商配置
     * @param clientFactory SDK 客户端工厂
     * @param jsonCodec 工具参数结构转换器
     * @return Runtime 使用的统一模型网关
     */
    @Bean
    RoutingModelGateway modelGateway(
            InfinityModelProperties properties,
            OpenAiClientFactory clientFactory,
            OpenAiJsonCodec jsonCodec
    ) {
        Map<String, ModelGateway> gateways = new LinkedHashMap<>();
        Map<ModelRef, ModelInfo> modelInfos = new LinkedHashMap<>();

        properties.safeProviders().forEach((providerId, providerProperties) -> {
            if (!providerProperties.isEnabled()) {
                return;
            }
            OpenAiProviderConfig config = providerProperties.toConfig(providerId);
            ModelGateway gateway = switch (config.protocol()) {
                case OPENAI_RESPONSES ->
                        new OpenAiResponsesModelGateway(config, clientFactory, jsonCodec);
                case OPENAI_CHAT_COMPLETIONS ->
                        new OpenAiChatCompletionsModelGateway(
                                config,
                                providerProperties.toChatWireProfile(),
                                clientFactory,
                                jsonCodec
                        );
                case FAKE -> throw new IllegalArgumentException(
                        "真实供应商配置不能使用 FAKE 协议：" + providerId
                );
            };
            if (gateways.putIfAbsent(providerId, gateway) != null) {
                throw new IllegalArgumentException("重复的模型供应商标识：" + providerId);
            }
            providerProperties.safeModels().forEach(modelProperties -> {
                ModelRef modelRef = new ModelRef(providerId, modelProperties.modelId());
                ModelInfo modelInfo = new ModelInfo(
                        modelRef,
                        config.protocol(),
                        modelProperties.toCapabilities(),
                        modelProperties.requiredBaseInstructions(),
                        config.protocol() == ModelProtocol.OPENAI_CHAT_COMPLETIONS
                                ? providerProperties.toChatWireProfile().fingerprintSource()
                                : "responses-v1",
                        config.routeFingerprint()
                );
                if (modelInfos.putIfAbsent(modelRef, modelInfo) != null) {
                    throw new IllegalArgumentException("重复模型配置：" + modelRef);
                }
            });
        });
        if (gateways.isEmpty()) {
            throw new IllegalStateException("至少需要显式启用一个真实模型供应商");
        }
        if (modelInfos.isEmpty()) {
            throw new IllegalStateException("至少需要为已启用供应商登记一个模型");
        }
        return new RoutingModelGateway(gateways, modelInfos);
    }
}
