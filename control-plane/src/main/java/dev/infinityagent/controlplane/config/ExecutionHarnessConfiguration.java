package dev.infinityagent.controlplane.config;

import dev.infinityagent.controlplane.execution.WorkerHttpExecutionGateway;
import dev.infinityagent.execution.ExecutionGateway;
import dev.infinityagent.policy.DefaultToolPolicyEngine;
import dev.infinityagent.policy.ToolPolicyEngine;
import dev.infinityagent.policy.approval.ApprovalDecisionPort;
import dev.infinityagent.policy.approval.ApprovalRequestPort;
import dev.infinityagent.runtime.tool.ToolAuthorizationRuntime;
import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tools.execution.support.SandboxProfileResolver;
import dev.infinityagent.tools.execution.diff.TurnDiffTracker;
import dev.infinityagent.tools.execution.tool.ApplyPatchTool;
import dev.infinityagent.tools.execution.tool.ExecProcessTool;
import dev.infinityagent.workspace.model.ThreadWorkspaceResolver;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpClient;
import java.time.Clock;

/**
 * 组装阶段五 Tool Orchestrator 的 Policy、Approval、ExecutionGateway 和写工具。
 *
 * <p>Policy 与 Approval 始终参与 Runtime 授权；真实写工具只有在独立 Worker 显式启用后
 * 才进入工具目录。Control Plane 只依赖 {@link ExecutionGateway}，不会依赖
 * {@code sandbox-docker} 或在本进程执行模型命令。</p>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InfinityExecutionProperties.class)
public class ExecutionHarnessConfiguration {

    /**
     * 创建所有写工具与查询 API 共享的 Turn 级差异追踪器。
     *
     * @return 进程内精确补丁聚合器
     */
    @Bean
    TurnDiffTracker turnDiffTracker() {
        return new TurnDiffTracker();
    }

    /**
     * 创建动态工具策略引擎。
     *
     * @param properties 受控执行配置
     * @return 不改变 Sandbox 能力边界的策略引擎
     */
    @Bean
    ToolPolicyEngine toolPolicyEngine(InfinityExecutionProperties properties) {
        return new DefaultToolPolicyEngine(properties.approvalMode());
    }

    /**
     * 创建 Runtime 工具授权边界，并接入 MySQL 审批请求和决定端口。
     *
     * @param policyEngine 动态策略引擎
     * @param requestPort 审批请求持久化端口
     * @param decisionPort 审批决定查询端口
     * @param clock 统一时钟
     * @return 工具授权运行时
     */
    @Bean
    ToolAuthorizationRuntime toolAuthorizationRuntime(
            ToolPolicyEngine policyEngine,
            ApprovalRequestPort requestPort,
            ApprovalDecisionPort decisionPort,
            Clock clock
    ) {
        return new ToolAuthorizationRuntime(policyEngine, requestPort, decisionPort, clock);
    }

    /**
     * 创建只用于 Worker 内部协议的 JDK HTTP 客户端。
     *
     * @param properties 受控执行配置
     * @return 带连接超时的 HTTP 客户端
     */
    @Bean("workerHttpClient")
    @ConditionalOnProperty(
            prefix = "infinity.agent.execution.worker",
            name = "enabled",
            havingValue = "true"
    )
    HttpClient workerHttpClient(InfinityExecutionProperties properties) {
        properties.validateEnabledWorker();
        return HttpClient.newBuilder()
                .connectTimeout(properties.worker().connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * 创建 Control Plane 到独立 Worker 的 HTTP ExecutionGateway。
     *
     * @param workerHttpClient 专用 JDK HTTP 客户端
     * @param jsonMapper Jackson 3 映射器
     * @param properties 受控执行配置
     * @return 远程执行网关
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "infinity.agent.execution.worker",
            name = "enabled",
            havingValue = "true"
    )
    ExecutionGateway executionGateway(
            @Qualifier("workerHttpClient") HttpClient workerHttpClient,
            JsonMapper jsonMapper,
            InfinityExecutionProperties properties
    ) {
        var worker = properties.worker();
        return new WorkerHttpExecutionGateway(
                workerHttpClient,
                jsonMapper,
                worker.baseUri(),
                worker.authenticationToken(),
                worker.requestTimeout(),
                worker.pollInterval(),
                worker.maximumResponseBytes()
        );
    }

    /**
     * 创建只能从可信配置选择 Sandbox Profile 的解析器。
     *
     * @param properties 受控执行配置
     * @return 不接受模型覆盖的沙箱配置解析器
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "infinity.agent.execution.worker",
            name = "enabled",
            havingValue = "true"
    )
    SandboxProfileResolver sandboxProfileResolver(InfinityExecutionProperties properties) {
        return properties::resolveProfile;
    }

    /**
     * 注册 Codex 格式补丁工具；真正写文件只发生在独立 Worker 沙箱。
     *
     * @param jsonMapper Jackson 3 映射器
     * @param workspaceResolver Thread 工作区解析器
     * @param sandboxProfileResolver 可信沙箱配置解析器
     * @param executionGateway 独立 Worker 网关
     * @param turnDiffTracker 所有写工具共享的 Turn 差异追踪器
     * @return apply_patch Agent Tool
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "infinity.agent.execution.worker",
            name = "enabled",
            havingValue = "true"
    )
    AgentTool applyPatchTool(
            JsonMapper jsonMapper,
            ThreadWorkspaceResolver workspaceResolver,
            SandboxProfileResolver sandboxProfileResolver,
            ExecutionGateway executionGateway,
            TurnDiffTracker turnDiffTracker
    ) {
        return new ApplyPatchTool(
                jsonMapper,
                workspaceResolver,
                sandboxProfileResolver,
                executionGateway,
                turnDiffTracker
        );
    }

    /**
     * 注册结构化进程工具；程序和参数不会经过宿主机 Shell 解释。
     *
     * @param jsonMapper Jackson 3 映射器
     * @param workspaceResolver Thread 工作区解析器
     * @param sandboxProfileResolver 可信沙箱配置解析器
     * @param executionGateway 独立 Worker 网关
     * @param turnDiffTracker 所有写工具共享的 Turn 差异追踪器
     * @return exec_process Agent Tool
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "infinity.agent.execution.worker",
            name = "enabled",
            havingValue = "true"
    )
    AgentTool execProcessTool(
            JsonMapper jsonMapper,
            ThreadWorkspaceResolver workspaceResolver,
            SandboxProfileResolver sandboxProfileResolver,
            ExecutionGateway executionGateway,
            TurnDiffTracker turnDiffTracker
    ) {
        return new ExecProcessTool(
                jsonMapper,
                workspaceResolver,
                sandboxProfileResolver,
                executionGateway,
                turnDiffTracker
        );
    }
}
