package dev.infinityagent.controlplane.config;

import dev.infinityagent.collaboration.AgentControl;
import dev.infinityagent.collaboration.CollaborationStore;
import dev.infinityagent.collaboration.CollaborationToolCodec;
import dev.infinityagent.collaboration.CollaborationToolSource;
import dev.infinityagent.collaboration.SubagentRuntime;
import dev.infinityagent.collaboration.SubagentWorkspace;
import dev.infinityagent.controlplane.collaboration.ControlPlaneSubagentRuntime;
import dev.infinityagent.controlplane.collaboration.GitWorktreeSubagentWorkspace;
import dev.infinityagent.controlplane.collaboration.JacksonCollaborationToolCodec;
import dev.infinityagent.governance.ProductionGovernance;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.workspace.model.WorkspaceRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;

/**
 * 组装 Codex 多代理 v2 语义、Runtime 适配和 Git Worktree 工程适配。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InfinityCollaborationProperties.class)
@ConditionalOnProperty(
        prefix = "infinity.agent.collaboration",
        name = "enabled",
        havingValue = "true"
)
public class CollaborationConfiguration {
    /**
     * 创建协作工具 JSON 编解码器。
     */
    @Bean
    CollaborationToolCodec collaborationToolCodec(JsonMapper jsonMapper) {
        return new JacksonCollaborationToolCodec(jsonMapper);
    }

    /**
     * 创建延迟解析主 Runtime 的子代理适配器，避免工具目录装配循环。
     */
    @Bean
    SubagentRuntime subagentRuntime(
            AgentStateStore stateStore,
            ObjectProvider<AgentRuntime> runtimeProvider,
            ProductionGovernance governance,
            Clock clock
    ) {
        return new ControlPlaneSubagentRuntime(
                stateStore,
                runtimeProvider::getObject,
                governance,
                clock
        );
    }

    /**
     * 创建由控制面管理固定根目录的 Git Worktree 供应器。
     */
    @Bean
    SubagentWorkspace subagentWorkspace(
            WorkspaceRegistry registry,
            InfinityCollaborationProperties properties
    ) {
        return new GitWorktreeSubagentWorkspace(registry, properties.worktreeRoot());
    }

    /**
     * 创建根 Agent 树控制面。
     */
    @Bean
    AgentControl agentControl(
            CollaborationStore store,
            SubagentRuntime runtime,
            SubagentWorkspace workspace,
            Clock clock,
            InfinityCollaborationProperties properties
    ) {
        return new AgentControl(
                store,
                runtime,
                workspace,
                clock,
                properties.maximumAgents(),
                properties.maximumDepth(),
                properties.maximumConcurrent()
        );
    }

    /**
     * 在应用开始接收任务前恢复持久化子代理的动态工作区注册。
     *
     * <p>恢复失败会阻止控制面启动，避免子代理在未知或错误工作区中继续执行。</p>
     */
    @Bean
    SmartInitializingSingleton subagentWorkspaceRecovery(
            CollaborationStore store,
            SubagentWorkspace workspace
    ) {
        return () -> store.listAll().forEach(workspace::restore);
    }

    /**
     * 注册 spawn、message、followup、wait、list 和 interrupt 六个工具。
     */
    @Bean
    CollaborationToolSource collaborationToolSource(
            AgentControl control,
            CollaborationToolCodec codec
    ) {
        return new CollaborationToolSource(control, codec);
    }
}
