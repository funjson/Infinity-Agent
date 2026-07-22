package dev.infinityagent.controlplane.config;

import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.openai.config.ChatInstructionRole;
import dev.infinityagent.model.openai.config.ChatTokenLimitField;
import dev.infinityagent.model.openai.config.ChatWireProfile;
import dev.infinityagent.model.openai.config.OpenAiProviderConfig;
import dev.infinityagent.model.protocol.ModelProtocol;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 绑定 Infinity Agent 模型供应商连接、线协议差异和模型能力目录。
 *
 * @param providers 供应商标识到配置的映射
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
     * <p>连接信息与模型能力刻意分离：同一供应商可以提供能力不同的多个模型。</p>
     *
     * @param enabled 是否启用供应商
     * @param protocol 供应商线协议
     * @param baseUrl 请求基础地址
     * @param apiKey 环境变量注入的访问凭证
     * @param timeout 单次请求超时
     * @param streaming 是否使用供应商流式端点
     * @param chatWire Chat Completions 线协议差异
     * @param models 该连接允许使用的静态模型能力目录
     */
    public record ProviderProperties(
            Boolean enabled,
            ModelProtocol protocol,
            String baseUrl,
            String apiKey,
            Duration timeout,
            Boolean streaming,
            ChatWireProperties chatWire,
            List<ModelProperties> models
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
         * 转换供应商连接配置；该对象不携带任何模型能力开关。
         *
         * @param providerId 供应商标识
         * @return 已校验连接配置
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
                    streaming == null || Boolean.TRUE.equals(streaming)
            );
        }

        /**
         * 返回保守的 Chat Completions 线协议配置。
         *
         * @return 线协议配置
         */
        public ChatWireProfile toChatWireProfile() {
            return chatWire == null ? ChatWireProfile.compatibleDefault() : chatWire.toProfile();
        }

        /**
         * 返回不可变模型能力配置；未知模型不会继承供应商级默认值。
         *
         * @return 模型标识到能力配置的映射
         */
        public List<ModelProperties> safeModels() {
            return models == null ? List.of() : List.copyOf(models);
        }

        /**
         * 返回脱敏后的配置说明，避免 record 默认字符串泄露 API Key。
         *
         * @return 安全配置说明
         */
        @Override
        public String toString() {
            return "ProviderProperties[enabled=" + enabled
                    + ", protocol=" + protocol
                    + ", baseUrl=***"
                    + ", apiKey=***, timeout=" + timeout
                    + ", streaming=" + streaming
                    + ", chatWire=" + chatWire
                    + ", models=" + safeModels().stream().map(ModelProperties::modelId).toList() + "]";
        }
    }

    /**
     * 绑定 Chat Completions 兼容端点的显式线协议能力。
     *
     * @param instructionRole 约束消息角色
     * @param tokenLimitField 输出上限字段
     * @param parallelToolCallsParameter 是否支持 parallel_tool_calls 参数
     * @param strictToolSchemaParameter 是否支持 Function.strict 参数
     * @param reasoningContentReplay 是否支持 reasoning_content 回放
     * @param streamUsageParameter 是否支持 stream_options.include_usage 参数
     */
    public record ChatWireProperties(
            ChatInstructionRole instructionRole,
            ChatTokenLimitField tokenLimitField,
            Boolean parallelToolCallsParameter,
            Boolean strictToolSchemaParameter,
            Boolean reasoningContentReplay,
            Boolean streamUsageParameter
    ) {
        /**
         * 转换为模型适配模块使用的不可变线协议配置。
         *
         * @return 线协议配置
         */
        public ChatWireProfile toProfile() {
            return new ChatWireProfile(
                    instructionRole == null ? ChatInstructionRole.SYSTEM : instructionRole,
                    tokenLimitField == null ? ChatTokenLimitField.MAX_TOKENS : tokenLimitField,
                    Boolean.TRUE.equals(parallelToolCallsParameter),
                    Boolean.TRUE.equals(strictToolSchemaParameter),
                    Boolean.TRUE.equals(reasoningContentReplay),
                    Boolean.TRUE.equals(streamUsageParameter)
            );
        }
    }

    /**
     * 绑定一个具体模型的能力开关。
     *
     * @param modelId 必须显式配置的模型标识
     * @param baseInstructions 必须显式配置的可信基础指令
     * @param functionTools 是否支持函数工具调用
     * @param parallelToolCalls 是否支持协议级并行工具调用
     * @param strictToolSchema 是否支持严格工具结构
     * @param reasoningStateReplay 是否支持推理状态回放
     */
    public record ModelProperties(
            String modelId,
            String baseInstructions,
            Boolean functionTools,
            Boolean parallelToolCalls,
            Boolean strictToolSchema,
            Boolean reasoningStateReplay
    ) {
        /**
         * 转换为静态模型能力；未声明能力默认关闭，函数工具默认开启。
         *
         * @return 模型能力
         */
        public ModelCapabilities toCapabilities() {
            return new ModelCapabilities(
                    functionTools == null || Boolean.TRUE.equals(functionTools),
                    Boolean.TRUE.equals(parallelToolCalls),
                    Boolean.TRUE.equals(strictToolSchema),
                    Boolean.TRUE.equals(reasoningStateReplay)
            );
        }

        /**
         * 返回经过非空校验但未改写格式的可信基础指令。
         *
         * <p>生产配置不得使用框架内置默认 Prompt；每个启用模型都必须通过配置显式
         * 提供正文。校验只判断空白，不会 {@code trim} 改变线协议内容。</p>
         *
         * @return 原始基础指令正文
         */
        public String requiredBaseInstructions() {
            Objects.requireNonNull(baseInstructions, "baseInstructions 不能为空");
            if (baseInstructions.isBlank()) {
                throw new IllegalArgumentException("baseInstructions 不能为空白");
            }
            return baseInstructions;
        }

        /**
         * 返回不暴露基础指令正文的安全配置说明。
         *
         * @return 脱敏模型配置
         */
        @Override
        public String toString() {
            return "ModelProperties[modelId=" + modelId
                    + ", baseInstructions=***"
                    + ", functionTools=" + functionTools
                    + ", parallelToolCalls=" + parallelToolCalls
                    + ", strictToolSchema=" + strictToolSchema
                    + ", reasoningStateReplay=" + reasoningStateReplay + "]";
        }
    }
}
