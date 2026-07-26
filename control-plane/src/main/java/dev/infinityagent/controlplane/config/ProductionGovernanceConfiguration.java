package dev.infinityagent.controlplane.config;

import dev.infinityagent.controlplane.governance.GovernanceDeadlineMonitor;
import dev.infinityagent.controlplane.governance.TenantContextFilter;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.governance.GovernancePolicy;
import dev.infinityagent.governance.GovernanceStore;
import dev.infinityagent.governance.ProductionGovernance;
import dev.infinityagent.runtime.model.ModelUsageListener;
import dev.infinityagent.runtime.model.RuntimeTelemetry;
import dev.infinityagent.controlplane.governance.MicrometerRuntimeTelemetry;
import io.micrometer.observation.ObservationRegistry;
import dev.infinityagent.runtime.store.AgentStateStore;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;

/**
 * 组装租户上下文、配额成本治理和模型用量观察器。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InfinityGovernanceProperties.class)
public class ProductionGovernanceConfiguration {
    /**
     * 创建生产治理策略快照。
     */
    @Bean
    GovernancePolicy governancePolicy(InfinityGovernanceProperties properties) {
        return properties.toPolicy();
    }

    /**
     * 创建生产治理服务。
     */
    @Bean
    ProductionGovernance productionGovernance(
            GovernanceStore store,
            GovernancePolicy policy,
            Clock clock
    ) {
        return new ProductionGovernance(store, policy, clock);
    }

    /**
     * 注册租户上下文过滤器。
     */
    @Bean
    FilterRegistrationBean<TenantContextFilter> tenantContextFilter(
            InfinityGovernanceProperties properties
    ) {
        FilterRegistrationBean<TenantContextFilter> registration =
                new FilterRegistrationBean<>(new TenantContextFilter(properties));
        registration.setOrder(-100);
        return registration;
    }

    /**
     * 把模型终态用量按 Thread 的持久化租户记入治理账本。
     */
    @Bean
    ModelUsageListener governanceModelUsageListener(
            AgentStateStore stateStore,
            ProductionGovernance governance
    ) {
        return (request, usage) -> {
            AgentThread thread = stateStore.findThread(request.threadId())
                    .orElseThrow(() -> new IllegalStateException("模型用量对应 Thread 不存在"));
            UUID usageId = UUID.nameUUIDFromBytes((
                    request.taskId() + "\n"
                            + request.stepId() + "\n"
                            + request.taskAttempt() + "\n"
                            + request.modelAttempt()
            ).getBytes(StandardCharsets.UTF_8));
            governance.recordModelUsage(
                    usageId,
                    thread.tenantRef(),
                    request.modelRef(),
                    usage
            );
        };
    }

    /**
     * 创建模型调用 OpenTelemetry 适配器。
     */
    @Bean
    RuntimeTelemetry runtimeTelemetry(ObservationRegistry registry) {
        return new MicrometerRuntimeTelemetry(registry);
    }

    /**
     * 创建低频治理截止时间监视器，并通过 Runtime 正常中断过期任务。
     */
    @Bean
    GovernanceDeadlineMonitor governanceDeadlineMonitor(
            GovernanceStore governanceStore,
            AgentStateStore stateStore,
            dev.infinityagent.runtime.api.AgentRuntime runtime,
            Clock clock,
            InfinityGovernanceProperties properties
    ) {
        return new GovernanceDeadlineMonitor(
                governanceStore,
                stateStore,
                runtime,
                clock,
                properties.getDeadlineScanInterval()
        );
    }
}
