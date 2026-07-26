package dev.infinityagent.controlplane.appserver;

import dev.infinityagent.appserver.spi.AppServerBackend;
import dev.infinityagent.controlplane.application.AgentFacade;
import dev.infinityagent.controlplane.approval.ApprovalApplicationService;
import dev.infinityagent.model.info.ModelInfoCatalog;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * 组装 App Server 协议适配器、事件桥和可选 stdio 生命周期。
 */
@Configuration(proxyBeanMethods = false)
public class AppServerConfiguration {
    /** 创建不依赖传输协议的控制面后端适配器。 */
    @Bean
    AppServerBackend appServerBackend(
            AgentFacade facade,
            ApprovalApplicationService approvalService,
            ModelInfoCatalog modelInfoCatalog
    ) {
        return new ControlPlaneAppServerBackend(facade, approvalService, modelInfoCatalog);
    }

    /** 创建无缓存事件桥；HTTP 模式下没有连接时保持空操作。 */
    @Bean
    AppServerEventBridge appServerEventBridge() {
        return new AppServerEventBridge();
    }

    /** 仅在显式启用时占用当前进程 stdio。 */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(
            prefix = "infinity.app-server",
            name = "enabled",
            havingValue = "true"
    )
    AppServerRuntime appServerRuntime(
            JsonMapper jsonMapper,
            AppServerBackend backend,
            AppServerEventBridge eventBridge,
            ConfigurableApplicationContext applicationContext,
            @Value("${infinity.app-server.server-version:0.10.0-SNAPSHOT}") String serverVersion
    ) {
        return new AppServerRuntime(
                jsonMapper,
                backend,
                eventBridge,
                applicationContext,
                serverVersion
        );
    }
}
