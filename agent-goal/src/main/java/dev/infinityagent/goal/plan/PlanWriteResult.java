package dev.infinityagent.goal.plan;

import java.util.Objects;
import java.util.Optional;

/**
 * 封装 Plan 完整快照条件写入结果。
 *
 * @param status 写入状态
 * @param currentPlan 写入后或冲突时的当前计划
 */
public record PlanWriteResult(PlanWriteStatus status, Optional<TaskPlan> currentPlan) {

    /**
     * 校验状态和可选当前计划存在。
     */
    public PlanWriteResult {
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(currentPlan, "currentPlan must not be null");
    }

    /**
     * 创建成功结果。
     */
    public static PlanWriteResult applied(TaskPlan plan) {
        return new PlanWriteResult(PlanWriteStatus.APPLIED, Optional.of(plan));
    }

    /**
     * 创建冲突结果；首次创建竞争失败时当前计划也必须存在。
     */
    public static PlanWriteResult conflict(TaskPlan currentPlan) {
        return new PlanWriteResult(PlanWriteStatus.CONFLICT, Optional.of(currentPlan));
    }
}
