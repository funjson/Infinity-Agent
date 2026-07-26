package dev.infinityagent.goal.plan;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示一次 update_plan 工具产生的完整计划快照命令。
 *
 * @param threadId 所属 Thread
 * @param turnId 所属 Turn
 * @param taskId 所属 Task
 * @param explanation 可选更新说明
 * @param items 完整步骤列表
 */
public record UpdatePlanCommand(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        String explanation,
        List<PlanItem> items
) {

    /**
     * 校验命令关联标识和步骤集合，具体计划不变量由 TaskPlan 再次验证。
     */
    public UpdatePlanCommand {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(items, "items must not be null");
        items = List.copyOf(items);
    }
}
