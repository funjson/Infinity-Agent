package dev.infinityagent.worker.config;

import dev.infinityagent.execution.ExecutionGateway;
import dev.infinityagent.sandbox.docker.DockerCliExecutionGateway;
import dev.infinityagent.sandbox.docker.DockerSandboxConfig;
import dev.infinityagent.worker.application.WorkerExecutionService;
import dev.infinityagent.worker.sandbox.TrustedSandboxProfiles;
import dev.infinityagent.worker.security.WorkerTokenVerifier;
import dev.infinityagent.worker.workspace.WorkerWorkspaceRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组装独立 Worker 的工作区、可信沙箱和 Docker 执行组件。
 */
@Configuration
public class WorkerConfiguration {
    /** 创建逻辑工作区注册表。 */
    @Bean
    WorkerWorkspaceRegistry workerWorkspaceRegistry(WorkerProperties properties) {
        return new WorkerWorkspaceRegistry(properties.workspaces());
    }

    /** 创建可信 Sandbox Profile 注册表。 */
    @Bean
    TrustedSandboxProfiles trustedSandboxProfiles(WorkerProperties properties) {
        return new TrustedSandboxProfiles(properties.sandboxProfiles());
    }

    /** 创建仅存在于 Worker 进程的 Docker 网关。 */
    @Bean(destroyMethod = "close")
    DockerCliExecutionGateway dockerCliExecutionGateway(
            WorkerProperties properties,
            WorkerWorkspaceRegistry workspaceRegistry
    ) {
        DockerSandboxConfig dockerConfig = new DockerSandboxConfig(
                properties.workerId(),
                properties.dockerBinary(),
                properties.patchEntrypoint(),
                properties.allowlistNetworkName(),
                properties.controlTimeout(),
                properties.ioDrainTimeout(),
                properties.maximumRetainedTerminalExecutions(),
                properties.workspaceProtectionMaxEntries(),
                properties.workspaceProtectionMaxDepth(),
                properties.workspaceProtectionMaxPaths()
        );
        return new DockerCliExecutionGateway(dockerConfig, workspaceRegistry);
    }

    /** 创建 Worker 应用服务。 */
    @Bean
    WorkerExecutionService workerExecutionService(
            ExecutionGateway executionGateway,
            TrustedSandboxProfiles trustedProfiles
    ) {
        return new WorkerExecutionService(executionGateway, trustedProfiles);
    }

    /** 创建不暴露 Token 正文的认证校验器。 */
    @Bean
    WorkerTokenVerifier workerTokenVerifier(WorkerProperties properties) {
        return new WorkerTokenVerifier(properties);
    }
}
