package dev.infinityagent.controlplane.config;

import dev.infinityagent.compaction.service.ContextCompactionService;
import dev.infinityagent.compaction.spi.CompactionTokenEstimator;
import dev.infinityagent.compaction.spi.ContextCompactor;
import dev.infinityagent.controlplane.compaction.LocalModelContextCompactor;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.runtime.compaction.ContextCompactionRuntime;
import dev.infinityagent.runtime.compaction.DefaultContextCompactionRuntime;
import dev.infinityagent.runtime.store.AgentStateStore;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * 组装阶段八 Local Compaction、预算判断和 Runtime 安全点适配器。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InfinityCompactionProperties.class)
public class CompactionConfiguration {

    /** 创建普通模型调用实现的 Local Compactor。 */
    @Bean
    ContextCompactor contextCompactor(
            ModelGateway modelGateway,
            InfinityCompactionProperties properties
    ) {
        return new LocalModelContextCompactor(
                modelGateway,
                Math.max(256, properties.getMaximumSummaryCharacters() / 3)
        );
    }

    /** 创建预算、重试和 Replacement History 安装服务。 */
    @Bean
    ContextCompactionService contextCompactionService(
            InfinityCompactionProperties properties,
            ContextCompactor compactor,
            AgentStateStore stateStore
    ) {
        return new ContextCompactionService(
                properties.toPolicy(),
                CompactionTokenEstimator.conservative(),
                compactor,
                stateStore
        );
    }

    /** 把压缩服务接入 RegularSessionTask 的模型采样安全点。 */
    @Bean
    ContextCompactionRuntime contextCompactionRuntime(
            InfinityCompactionProperties properties,
            AgentStateStore stateStore,
            ContextCompactionService service,
            Clock clock
    ) {
        if (!properties.isEnabled()) {
            return ContextCompactionRuntime.noop();
        }
        return new DefaultContextCompactionRuntime(stateStore, service, clock);
    }
}
