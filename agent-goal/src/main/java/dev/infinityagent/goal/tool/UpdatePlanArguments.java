package dev.infinityagent.goal.tool;

import dev.infinityagent.goal.plan.PlanItem;

import java.util.List;
import java.util.Objects;

/**
 * 表示 update_plan 工具的模型可见完整快照参数。
 *
 * @param explanation 可选的计划变更说明
 * @param plan 完整、有序的步骤列表
 */
public record UpdatePlanArguments(String explanation, List<PlanItem> plan) {

    /**
     * 防御性复制计划列表，具体步骤不变量由 TaskPlan 验证。
     */
    public UpdatePlanArguments {
        Objects.requireNonNull(plan, "plan must not be null");
        plan = List.copyOf(plan);
    }
}
