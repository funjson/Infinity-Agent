package dev.infinityagent.controlplane.config;

import dev.infinityagent.controlplane.goal.GoalContinuationCoordinator;
import dev.infinityagent.controlplane.goal.GoalUsageTrackerAdapter;
import dev.infinityagent.controlplane.goal.GoalTurnErrorListener;
import dev.infinityagent.controlplane.goal.JacksonGoalToolArgumentCodec;
import dev.infinityagent.controlplane.goal.WorldStateGoalRevisionFenceResolver;
import dev.infinityagent.goal.plan.PlanService;
import dev.infinityagent.goal.plan.PlanStore;
import dev.infinityagent.goal.service.GoalService;
import dev.infinityagent.goal.store.GoalStore;
import dev.infinityagent.goal.tool.CreateGoalTool;
import dev.infinityagent.goal.tool.GetGoalTool;
import dev.infinityagent.goal.tool.GoalRevisionFenceResolver;
import dev.infinityagent.goal.tool.GoalToolArgumentCodec;
import dev.infinityagent.goal.tool.UpdateGoalTool;
import dev.infinityagent.goal.tool.UpdatePlanTool;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.goal.GoalUsageTracker;
import dev.infinityagent.runtime.scheduler.TaskCompletionListener;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.tool.AgentTool;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;

/**
 * 组装与 Codex Goal Extension、Goal Tools 和 update_plan 对齐的阶段七组件。
 */
@Configuration(proxyBeanMethods = false)
public class GoalConfiguration {

    /**
     * 创建持久化 Goal 应用服务。
     *
     * @param goalStore MySQL Goal Store
     * @param clock Runtime 统一时钟
     * @return Goal 服务
     */
    @Bean
    GoalService goalService(GoalStore goalStore, Clock clock) {
        return new GoalService(goalStore, clock, java.util.UUID::randomUUID);
    }

    /**
     * 创建持久化 Plan 应用服务。
     *
     * @param planStore MySQL Plan Store
     * @param clock Runtime 统一时钟
     * @return Plan 服务
     */
    @Bean
    PlanService planService(PlanStore planStore, Clock clock) {
        return new PlanService(planStore, clock);
    }

    /**
     * 创建严格 Jackson 3 Goal Tool 编解码器。
     *
     * @param jsonMapper Jackson 3 映射器
     * @return Goal 工具编解码器
     */
    @Bean
    GoalToolArgumentCodec goalToolArgumentCodec(JsonMapper jsonMapper) {
        return new JacksonGoalToolArgumentCodec(jsonMapper);
    }

    /**
     * 创建从持久化 Step World State 恢复 Goal fence 的解析器。
     *
     * @param stateStore Agent 状态存储
     * @return Goal fence 解析器
     */
    @Bean
    GoalRevisionFenceResolver goalRevisionFenceResolver(AgentStateStore stateStore) {
        return new WorldStateGoalRevisionFenceResolver(stateStore);
    }

    /**
     * 把模型采样用量绑定到采样时 Goal identity。
     *
     * @param goalService Goal 服务
     * @param fenceResolver Goal fence 解析器
     * @param stateStore Agent 状态存储
     * @param clock Runtime 统一时钟
     * @return Runtime Goal 使用量扩展
     */
    @Bean
    GoalUsageTracker goalUsageTracker(
            GoalService goalService,
            GoalRevisionFenceResolver fenceResolver,
            AgentStateStore stateStore,
            Clock clock
    ) {
        return new GoalUsageTrackerAdapter(goalService, fenceResolver, stateStore, clock);
    }

    /**
     * 创建 Thread Idle 后的 Goal 自动续跑协调器。
     *
     * @param goalStore Goal 当前事实存储
     * @param stateStore 活动 Task 与 Turn 事实存储
     * @param turnErrorReconciler 终止错误恢复对账器
     * @param runtimeProvider 延迟解析 Runtime，避免 Bean 构造环
     * @return 可关闭的 Goal continuation 组件
     */
    @Bean(destroyMethod = "close")
    GoalContinuationCoordinator goalContinuationCoordinator(
            GoalStore goalStore,
            AgentStateStore stateStore,
            GoalTurnErrorListener turnErrorReconciler,
            ObjectProvider<AgentRuntime> runtimeProvider
    ) {
        return new GoalContinuationCoordinator(
                goalStore,
                stateStore,
                turnErrorReconciler,
                runtimeProvider
        );
    }

    /**
     * 把 Goal continuation 注册为调度器 Thread Idle 扩展。
     *
     * @param coordinator Goal continuation 协调器
     * @return Task 完成监听器
     */
    @Bean
    TaskCompletionListener goalTaskCompletionListener(GoalContinuationCoordinator coordinator) {
        return coordinator;
    }

    /**
     * 把终止性 Turn Error 映射为活动 Goal 的 BLOCKED 或 USAGE_LIMITED 状态。
     *
     * @param goalService Goal 服务
     * @param stateStore Runtime Step 与 World State 存储
     * @param jsonMapper Spring Boot 4 Jackson 3 映射器
     * @return Turn Error 生命周期扩展
     */
    @Bean
    GoalTurnErrorListener goalTurnErrorListener(
            GoalService goalService,
            AgentStateStore stateStore,
            JsonMapper jsonMapper
    ) {
        return new GoalTurnErrorListener(goalService, stateStore, jsonMapper);
    }

    /** 注册只读 get_goal 工具。 */
    @Bean
    AgentTool getGoalTool(GoalService goalService, GoalToolArgumentCodec codec) {
        return new GetGoalTool(goalService, codec);
    }

    /**
     * 注册与 Codex 工具契约一致的 create_goal 工具。
     *
     * <p>“仅在显式请求时调用”由模型可见工具描述和开发者指令约束；执行器不再使用
     * 关键词或来源分类器伪造确定性的意图识别。</p>
     */
    @Bean
    AgentTool createGoalTool(GoalService goalService, GoalToolArgumentCodec codec) {
        return new CreateGoalTool(goalService, codec);
    }

    /** 注册带 Step revision fence 的 update_goal 工具。 */
    @Bean
    AgentTool updateGoalTool(
            GoalService goalService,
            GoalToolArgumentCodec codec,
            GoalRevisionFenceResolver fenceResolver
    ) {
        return new UpdateGoalTool(goalService, codec, fenceResolver);
    }

    /** 注册完整快照语义的 update_plan 工具。 */
    @Bean
    AgentTool updatePlanTool(PlanService planService, GoalToolArgumentCodec codec) {
        return new UpdatePlanTool(planService, codec);
    }
}
