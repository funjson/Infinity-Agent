package dev.infinityagent.goal.plan;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示某个 Task 最近一次 update_plan 调用产生的完整计划快照。
 *
 * <p>Plan 是进度沟通结构，不是 Task 完成事实。即使所有步骤均为 COMPLETED，Harness
 * 仍必须依据模型输出、工具结果和任务生命周期决定是否结束。</p>
 *
 * @param threadId 所属 Thread
 * @param turnId 所属 Turn
 * @param taskId 所属 Task
 * @param revision 从一开始递增的计划修订号
 * @param explanation 可选的计划更新说明
 * @param items 完整、有序的计划步骤快照
 * @param updatedAt 快照更新时间
 */
public record TaskPlan(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        long revision,
        String explanation,
        List<PlanItem> items,
        Instant updatedAt
) {

    /**
     * 校验关联标识、修订号、步骤列表和单一进行中步骤不变量。
     */
    public TaskPlan {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(items, "items must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (revision < 1) {
            throw new IllegalArgumentException("revision must be positive");
        }
        explanation = normalizeOptionalText(explanation);
        items = List.copyOf(items);
        long inProgressCount = items.stream()
                .filter(item -> item.status() == PlanItemStatus.IN_PROGRESS)
                .count();
        if (inProgressCount > 1) {
            throw new IllegalArgumentException("plan must contain at most one IN_PROGRESS item");
        }
    }

    /**
     * 创建修订号为一的首个完整计划快照。
     *
     * @param threadId 所属 Thread
     * @param turnId 所属 Turn
     * @param taskId 所属 Task
     * @param explanation 可选更新说明
     * @param items 完整步骤列表
     * @param now 更新时间
     * @return 首个计划快照
     */
    public static TaskPlan create(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            String explanation,
            List<PlanItem> items,
            Instant now
    ) {
        return new TaskPlan(threadId, turnId, taskId, 1, explanation, items, now);
    }

    /**
     * 使用完整步骤列表替换当前快照，而不是增量修改单个步骤。
     *
     * @param nextExplanation 可选更新说明
     * @param nextItems 新的完整步骤列表
     * @param now 更新时间
     * @return 修订号递增一的新计划；内容未变化时返回当前对象
     */
    public TaskPlan replace(String nextExplanation, List<PlanItem> nextItems, Instant now) {
        Objects.requireNonNull(nextItems, "nextItems must not be null");
        Objects.requireNonNull(now, "now must not be null");
        String normalizedExplanation = normalizeOptionalText(nextExplanation);
        List<PlanItem> immutableItems = List.copyOf(nextItems);
        if (Objects.equals(explanation, normalizedExplanation) && items.equals(immutableItems)) {
            return this;
        }
        return new TaskPlan(
                threadId,
                turnId,
                taskId,
                revision + 1,
                normalizedExplanation,
                immutableItems,
                now
        );
    }

    /**
     * 把空白说明规范化为无说明，避免仅由空白差异推进 revision。
     */
    private static String normalizeOptionalText(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }
}
