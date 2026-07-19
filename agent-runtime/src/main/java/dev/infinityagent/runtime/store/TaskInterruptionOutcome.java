package dev.infinityagent.runtime.store;

/**
 * 描述持久化中断请求的原子裁决结果。
 */
public enum TaskInterruptionOutcome {
    /** 当前 task attempt 首次进入中断状态，且取消请求 Item 已在同一边界内追加。 */
    REQUESTED,
    /** 当前 task attempt 已经处于中断状态；重复请求不会追加第二条审计事实。 */
    ALREADY_REQUESTED,
    /** 任务不存在、attempt 已变化，或当前状态不再允许请求中断。 */
    LOST_RACE
}
