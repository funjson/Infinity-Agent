package dev.infinityagent.goal.plan;

/**
 * 定义 Codex update_plan 工具公开的步骤状态集合。
 */
public enum PlanItemStatus {
    /** 步骤尚未开始。 */
    PENDING,
    /** 步骤正在进行；一个计划最多只能有一个该状态步骤。 */
    IN_PROGRESS,
    /** 步骤已经完成。 */
    COMPLETED
}
