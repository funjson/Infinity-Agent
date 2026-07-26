package dev.infinityagent.goal.tool;

import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.plan.TaskPlan;

import java.util.Optional;

/**
 * 隔离 Tool JSON 协议与纯 Java Goal/Plan 领域模型。
 *
 * <p>该端口避免基础模块依赖 Jackson。Spring Boot 4 集成层应使用 Jackson 3 实现严格
 * 解码，并拒绝未知字段、类型漂移和超出预算的参数正文。</p>
 */
public interface GoalToolArgumentCodec {

    /**
     * 严格解析 create_goal 参数。
     *
     * @param argumentsJson 模型生成的原始 JSON
     * @return 创建参数
     */
    CreateGoalArguments decodeCreateGoal(String argumentsJson);

    /**
     * 严格解析 update_goal 参数。
     *
     * @param argumentsJson 模型生成的原始 JSON
     * @return 状态更新参数
     */
    UpdateGoalArguments decodeUpdateGoal(String argumentsJson);

    /**
     * 严格解析 update_plan 参数。
     *
     * @param argumentsJson 模型生成的原始 JSON
     * @return 完整计划参数
     */
    UpdatePlanArguments decodeUpdatePlan(String argumentsJson);

    /**
     * 把当前 Goal 编码为稳定、模型可见的 JSON，空值应明确表达当前没有目标。
     *
     * @param goal 可选当前 Goal
     * @return 模型可见 JSON
     */
    String encodeGoal(Optional<ThreadGoal> goal);

    /**
     * 把完整计划快照编码为稳定、模型可见的 JSON。
     *
     * @param plan 当前计划
     * @return 模型可见 JSON
     */
    String encodePlan(TaskPlan plan);
}
