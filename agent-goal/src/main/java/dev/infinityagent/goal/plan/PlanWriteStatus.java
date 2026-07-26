package dev.infinityagent.goal.plan;

/**
 * 定义 Plan Store 完整快照替换的条件写入结果。
 */
public enum PlanWriteStatus {
    /** 期望 revision 匹配且快照已写入。 */
    APPLIED,
    /** 当前 revision 已被其他执行者推进。 */
    CONFLICT
}
