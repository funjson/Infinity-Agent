package dev.infinityagent.controlplane.config;

import dev.infinityagent.controlplane.memory.CanonicalRolloutMemorySourceReader;
import dev.infinityagent.controlplane.memory.GatewayMemoryModel;
import dev.infinityagent.controlplane.memory.JacksonMemoryToolArgumentCodec;
import dev.infinityagent.controlplane.memory.MemoryPipelineMonitor;
import dev.infinityagent.controlplane.memory.MemorySecretRedactor;
import dev.infinityagent.controlplane.memory.MemoryTaskCompletionListener;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.memory.service.MemoryPipeline;
import dev.infinityagent.memory.spi.MemoryModel;
import dev.infinityagent.memory.spi.MemorySourceReader;
import dev.infinityagent.memory.spi.MemoryStore;
import dev.infinityagent.memory.tool.MemoryToolArgumentCodec;
import dev.infinityagent.memory.tool.ReadMemoryTool;
import dev.infinityagent.memory.tool.SearchMemoryTool;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.info.ModelInfoCatalog;
import dev.infinityagent.rollout.store.RolloutStore;
import dev.infinityagent.runtime.scheduler.TaskCompletionListener;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.tool.AgentTool;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 组装阶段九长期记忆的提取、整合、渐进工具和后台生命周期。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InfinityMemoryProperties.class)
@ConditionalOnProperty(
        prefix = "infinity.agent.memory",
        name = "enabled",
        havingValue = "true"
)
public class MemoryConfiguration {

    /** 创建记忆正文 Secret 过滤器。 */
    @Bean
    MemorySecretRedactor memorySecretRedactor() {
        return new MemorySecretRedactor();
    }

    /** 创建 canonical Rollout 记忆来源读取器。 */
    @Bean
    MemorySourceReader memorySourceReader(
            RolloutStore rolloutStore,
            AgentStateStore stateStore,
            MemorySecretRedactor redactor,
            InfinityMemoryProperties properties
    ) {
        return new CanonicalRolloutMemorySourceReader(
                rolloutStore,
                stateStore,
                redactor,
                properties.getMaximumSourceCharacters()
        );
    }

    /** 创建使用已配置供应商的两阶段记忆模型。 */
    @Bean
    MemoryModel memoryModel(
            ModelGateway modelGateway,
            ModelInfoCatalog modelInfoCatalog,
            JsonMapper jsonMapper,
            MemorySecretRedactor redactor,
            Clock clock,
            InfinityMemoryProperties properties
    ) {
        return new GatewayMemoryModel(
                modelGateway,
                modelInfoCatalog,
                new ModelRef(properties.getProviderId(), properties.getModelId()),
                jsonMapper,
                redactor,
                clock,
                properties.getMaximumOutputTokens()
        );
    }

    /** 创建受配置并发上限约束的阶段一虚拟线程执行器。 */
    @Bean(destroyMethod = "close")
    ExecutorService memoryExtractionExecutor(InfinityMemoryProperties properties) {
        return Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual()
                        .name("infinity-memory-extraction-", 0)
                        .factory()
        );
    }

    /** 创建带租约的两阶段记忆流水线。 */
    @Bean
    MemoryPipeline memoryPipeline(
            MemoryStore store,
            MemorySourceReader sourceReader,
            MemoryModel model,
            Clock clock,
            @Qualifier("memoryExtractionExecutor") ExecutorService memoryExtractionExecutor,
            InfinityMemoryProperties properties
    ) {
        return new MemoryPipeline(
                "memory-" + UUID.randomUUID(),
                properties.toPolicy(),
                store,
                sourceReader,
                model,
                clock,
                new BoundedMemoryExecutor(
                        memoryExtractionExecutor,
                        properties.getExtractionConcurrency()
                )
        );
    }

    /** 创建 Task 完成后的候选登记监听器。 */
    @Bean
    TaskCompletionListener memoryTaskCompletionListener(MemoryStore store, Clock clock) {
        return new MemoryTaskCompletionListener(store, clock);
    }

    /** 创建严格的记忆工具 JSON 编解码器。 */
    @Bean
    MemoryToolArgumentCodec memoryToolArgumentCodec(JsonMapper jsonMapper) {
        return new JacksonMemoryToolArgumentCodec(jsonMapper);
    }

    /** 注册 search_memory 渐进搜索工具。 */
    @Bean
    AgentTool searchMemoryTool(MemoryStore store, MemoryToolArgumentCodec codec) {
        return new SearchMemoryTool(store, codec);
    }

    /** 注册 read_memory 详细读取工具。 */
    @Bean
    AgentTool readMemoryTool(MemoryStore store, MemoryToolArgumentCodec codec) {
        return new ReadMemoryTool(store, codec);
    }

    /** 创建记忆后台周期执行器。 */
    @Bean(destroyMethod = "close")
    MemoryPipelineMonitor memoryPipelineMonitor(
            MemoryPipeline pipeline,
            InfinityMemoryProperties properties
    ) {
        return new MemoryPipelineMonitor(pipeline, properties.getScanInterval());
    }
}
