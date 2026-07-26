package dev.infinityagent.goal.plan;

/**
 * 定义 update_plan 可安全返回给模型的稳定错误码。
 */
public enum PlanErrorCode {
    /** 当前计划已被另一个执行者更新。 */
    STALE_PLAN_REVISION,
    /** 同一 Task 被错误地关联到不同 Thread 或 Turn。 */
    PLAN_TASK_OWNERSHIP_MISMATCH
}
