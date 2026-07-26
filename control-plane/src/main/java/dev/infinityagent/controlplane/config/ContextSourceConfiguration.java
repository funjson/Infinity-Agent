package dev.infinityagent.controlplane.config;

import dev.infinityagent.contextsource.ContextSource;
import dev.infinityagent.contextsource.ContextSourceResultCodec;
import dev.infinityagent.contextsource.ContextSourceTool;
import dev.infinityagent.controlplane.contextsource.JacksonContextSourceResultCodec;
import dev.infinityagent.tool.catalog.AgentToolSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/**
 * 把已配置 Web、RAG 或企业知识源统一适配为延迟工具来源。
 */
@Configuration(proxyBeanMethods = false)
public class ContextSourceConfiguration {

    /** 创建统一上下文结果编码器。 */
    @Bean
    ContextSourceResultCodec contextSourceResultCodec(JsonMapper jsonMapper) {
        return new JacksonContextSourceResultCodec(jsonMapper);
    }

    /**
     * 把实际注册的 ContextSource 转成 AgentToolSource。
     *
     * <p>没有具体 Provider 时返回空集合，不注册虚假的 web_search、RAG 或 deep
     * research 工具。</p>
     */
    @Bean
    AgentToolSource contextSourceAgentToolSource(
            List<ContextSource> sources,
            ContextSourceResultCodec codec
    ) {
        return () -> sources.stream()
                .map(source -> new ContextSourceTool(source, codec))
                .toList();
    }
}
