package dev.infinityagent.runtime.store;

/** 定义任务聚合终结事务的裁决结果。 */
public enum TaskFinalizationOutcome {
    /** Task、Turn、Thread 和终态 Item 已在同一事务中提交。 */
    FINALIZED,
    /** task attempt 或当前状态已经变化，调用者失去终结权。 */
    LOST_RACE,
    /** 成功终结前发现新的 Steer 输入，Turn Loop 必须继续采样。 */
    INPUT_PENDING
}
