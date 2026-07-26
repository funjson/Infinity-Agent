package dev.infinityagent.controlplane.config;

import dev.infinityagent.controlplane.bootstrap.RuntimeRecoveryMonitor;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.info.ModelInfoCatalog;
import dev.infinityagent.model.stream.ModelStreamObserver;
import dev.infinityagent.runtime.harness.AgentHarness;
import dev.infinityagent.runtime.config.AgentHarnessConfig;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.scheduler.AgentTaskScheduler;
import dev.infinityagent.runtime.model.ModelInvocationRuntime;
import dev.infinityagent.runtime.model.ModelUsageListener;
import dev.infinityagent.runtime.model.RuntimeTelemetry;
import dev.infinityagent.runtime.harness.RegularSessionTask;
import dev.infinityagent.runtime.harness.ReviewSessionTask;
import dev.infinityagent.runtime.goal.GoalUsageTracker;
import dev.infinityagent.runtime.compaction.ContextCompactionRuntime;
import dev.infinityagent.runtime.scheduler.TaskCompletionListener;
import dev.infinityagent.runtime.harness.TurnErrorListener;
import dev.infinityagent.runtime.support.Sleeper;
import dev.infinityagent.runtime.step.StepContextFactory;
import dev.infinityagent.runtime.tool.ToolCallRuntime;
import dev.infinityagent.runtime.tool.ToolAuthorizationRuntime;
import dev.infinityagent.runtime.tool.ToolRegistry;
import dev.infinityagent.runtime.tool.ToolActivationStore;
import dev.infinityagent.runtime.tool.ToolCatalogState;
import dev.infinityagent.runtime.tool.ToolSearchCodec;
import dev.infinityagent.runtime.tool.ToolSearchTool;
import dev.infinityagent.runtime.step.WorldStateProvider;
import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.catalog.AgentToolSource;
import dev.infinityagent.controlplane.tool.JacksonToolSearchCodec;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 组装 Agent Runtime、Harness、调度器、模型和正式工具 Bean。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InfinityAgentRuntimeProperties.class)
public class AgentRuntimeConfiguration {

    /**
     * 提供统一的 UTC 时钟，便于运行时测试替换和时间语义审计。
     *
     * @return UTC 时钟
     */
    @Bean
    Clock agentClock() {
        return Clock.systemUTC();
    }

    /**
     * 把 Spring 配置转换为不依赖框架的 Runtime 配置对象。
     *
     * @param properties 外部配置属性
     * @return Harness 配置
     */
    @Bean
    AgentHarnessConfig agentHarnessConfig(InfinityAgentRuntimeProperties properties) {
        return properties.toHarnessConfig();
    }

    /**
     * 创建工具执行虚拟线程池，并由 Spring 在容器关闭时统一释放。
     *
     * @return 工具执行器
     */
    @Bean(destroyMethod = "close")
    ExecutorService toolExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * 汇总所有工具 Bean，并校验工具名称唯一性。
     *
     * @param tools Spring 容器中的工具集合
     * @return 工具注册表
     */
    @Bean
    ToolCatalogState toolCatalogState() {
        return new ToolCatalogState();
    }

    /**
     * 创建 tool_search 的严格 JSON 编解码器。
     */
    @Bean
    ToolSearchCodec toolSearchCodec(JsonMapper jsonMapper) {
        return new JacksonToolSearchCodec(jsonMapper);
    }

    /**
     * 注册始终直接可见的渐进工具搜索入口。
     */
    @Bean
    AgentTool toolSearchTool(
            ToolCatalogState catalogState,
            ToolActivationStore activationStore,
            ToolSearchCodec codec,
            Clock clock
    ) {
        return new ToolSearchTool(catalogState, activationStore, codec, clock);
    }

    /**
     * 汇总内置工具和外部工具来源，并按 Thread 激活状态生成模型可见目录。
     *
     * @param tools Spring 容器中的内置工具集合
     * @param sources MCP 等外部工具来源
     * @param activationStore Thread 工具激活存储
     * @param catalogState 可搜索目录快照
     * @return 工具注册表
     */
    @Bean
    ToolRegistry toolRegistry(
            List<AgentTool> tools,
            List<AgentToolSource> sources,
            ToolActivationStore activationStore,
            ToolCatalogState catalogState
    ) {
        return new ToolRegistry(tools, sources, activationStore, catalogState);
    }

    /**
     * 创建步骤快照工厂，固定每次模型采样的工具目录和世界状态。
     *
     * @param worldStateProvider 世界状态提供器
     * @param toolRegistry 工具注册表
     * @return 步骤上下文工厂
     */
    @Bean
    StepContextFactory stepContextFactory(
            WorldStateProvider worldStateProvider,
            ToolRegistry toolRegistry
    ) {
        return new StepContextFactory(worldStateProvider, toolRegistry);
    }

    /**
     * 创建带重试、退避和持久化事件的模型调用运行时。
     *
     * @param modelGateway 模型网关
     * @param stateStore 状态存储
     * @param clock 统一时钟
     * @param config Harness 配置
     * @param usageListeners 模型用量旁路观察器
     * @param streamObservers 模型流式事件的有界旁路观察器
     * @param telemetry Runtime 模型调用遥测
     * @return 模型调用运行时
     */
    @Bean
    ModelInvocationRuntime modelInvocationRuntime(
            ModelGateway modelGateway,
            AgentStateStore stateStore,
            Clock clock,
            AgentHarnessConfig config,
            List<ModelUsageListener> usageListeners,
            List<ModelStreamObserver> streamObservers,
            RuntimeTelemetry telemetry
    ) {
        ModelStreamObserver streamObserver = ModelStreamObserver.NONE;
        for (ModelStreamObserver observer : streamObservers) {
            streamObserver = streamObserver.andThen(observer);
        }
        return new ModelInvocationRuntime(
                modelGateway,
                stateStore,
                clock,
                config.modelMaxRetries(),
                config.retryInitialDelay(),
                config.retryMaximumDelay(),
                Sleeper.system(),
                streamObserver,
                ModelUsageListener.compose(usageListeners),
                telemetry
        );
    }

    /**
     * 创建负责派发边界、并行栅栏和恢复账本的工具运行时。
     *
     * @param stateStore 状态存储
     * @param worldStateProvider 世界状态提供器
     * @param authorizationRuntime 工具授权运行时
     * @param toolExecutor 工具执行器
     * @param clock 统一时钟
     * @return 工具调用运行时
     */
    @Bean
    ToolCallRuntime toolCallRuntime(
            AgentStateStore stateStore,
            WorldStateProvider worldStateProvider,
            ToolAuthorizationRuntime authorizationRuntime,
            ExecutorService toolExecutor,
            Clock clock
    ) {
        return new ToolCallRuntime(
                stateStore,
                worldStateProvider,
                authorizationRuntime,
                toolExecutor,
                clock
        );
    }

    /**
     * 组装统一任务生命周期外壳及其 SessionTask 实现。
     *
     * @param stateStore 状态存储
     * @param stepContextFactory 步骤上下文工厂
     * @param modelInvocationRuntime 模型调用运行时
     * @param toolCallRuntime 工具调用运行时
     * @param goalUsageTracker Goal 使用量生命周期扩展
     * @param turnErrorListener Turn 错误生命周期扩展
     * @param clock 统一时钟
     * @return Agent 生命周期外壳
     */
    @Bean
    AgentHarness agentHarness(
            AgentStateStore stateStore,
            StepContextFactory stepContextFactory,
            ModelInfoCatalog modelInfoCatalog,
            ModelInvocationRuntime modelInvocationRuntime,
            ToolCallRuntime toolCallRuntime,
            GoalUsageTracker goalUsageTracker,
            TurnErrorListener turnErrorListener,
            ContextCompactionRuntime compactionRuntime,
            Clock clock
    ) {
        return new AgentHarness(
                stateStore,
                stepContextFactory,
                modelInfoCatalog,
                modelInvocationRuntime,
                toolCallRuntime,
                goalUsageTracker,
                turnErrorListener,
                compactionRuntime,
                clock,
                List.of(new RegularSessionTask(), new ReviewSessionTask())
        );
    }

    /**
     * 创建有界调度器，负责任务 Lease、心跳与中断升级。
     *
     * @param stateStore 状态存储
     * @param agentHarness Agent 生命周期外壳
     * @param clock 统一时钟
     * @param config Harness 配置
     * @param completionListeners Thread Idle 生命周期扩展集合
     * @return Agent 任务调度器
     */
    @Bean
    AgentTaskScheduler agentTaskScheduler(
            AgentStateStore stateStore,
            AgentHarness agentHarness,
            Clock clock,
            AgentHarnessConfig config,
            List<TaskCompletionListener> completionListeners
    ) {
        return new AgentTaskScheduler(
                stateStore,
                agentHarness,
                clock,
                config,
                TaskCompletionListener.compose(completionListeners)
        );
    }

    /**
     * 创建控制面使用的 Runtime 入口，并在容器关闭时释放会话提交循环。
     *
     * @param stateStore 状态存储
     * @param scheduler 任务调度器
     * @param modelInfoCatalog 当前节点可用的模型目录
     * @param config Harness 配置
     * @param clock 统一时钟
     * @return Agent Runtime 入口
     */
    @Bean(destroyMethod = "close")
    AgentRuntime agentRuntime(
            AgentStateStore stateStore,
            AgentTaskScheduler scheduler,
            ModelInfoCatalog modelInfoCatalog,
            AgentHarnessConfig config,
            Clock clock
    ) {
        return new AgentRuntime(
                stateStore,
                scheduler,
                modelInfoCatalog,
                config,
                clock
        );
    }

    /**
     * 注册启动扫描和周期扫描共用的失效租约恢复监视器。
     *
     * @param agentRuntime Agent 运行时入口
     * @param properties Runtime 外部配置
     * @return 可随 Spring 容器关闭的恢复监视器
     */
    @Bean(destroyMethod = "close")
    RuntimeRecoveryMonitor runtimeRecoveryMonitor(
            AgentRuntime agentRuntime,
            InfinityAgentRuntimeProperties properties
    ) {
        return new RuntimeRecoveryMonitor(agentRuntime, properties.getRecoveryScanInterval());
    }
}
