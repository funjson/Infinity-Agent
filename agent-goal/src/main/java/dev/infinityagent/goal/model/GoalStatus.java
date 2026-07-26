package dev.infinityagent.goal.model;

/**
 * 定义 Codex App Server 公开的 Thread Goal 状态集合。
 *
 * <p>这些状态描述目标控制面的事实，不等同于 Task、Turn 或 Thread 的执行终态。</p>
 */
public enum GoalStatus {
    /** 目标处于活动状态，Runtime 可以继续为其执行 Turn。 */
    ACTIVE,
    /** 用户或控制面暂停了目标，保留目标和使用量以便后续恢复。 */
    PAUSED,
    /** 目标因明确阻塞条件无法继续，需要外部状态改变或用户输入。 */
    BLOCKED,
    /** 目标受上游使用配额限制，当前不能继续消耗模型能力。 */
    USAGE_LIMITED,
    /** 目标达到显式 Token 预算，Runtime 不应再自动推进。 */
    BUDGET_LIMITED,
    /** 目标已经实现且没有剩余必做工作。 */
    COMPLETE
}
