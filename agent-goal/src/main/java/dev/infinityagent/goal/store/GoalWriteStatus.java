package dev.infinityagent.goal.store;

/**
 * 定义 Goal Store 条件写入的稳定结果。
 */
public enum GoalWriteStatus {
    /** 条件满足且写入已经生效。 */
    APPLIED,
    /** Thread 当前不存在 Goal。 */
    NOT_FOUND,
    /** 当前 Goal 身份或修订号与调用方快照不一致。 */
    CONFLICT
}
