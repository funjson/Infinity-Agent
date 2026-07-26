package dev.infinityagent.goal.service;

/**
 * 定义 Goal Service 可安全返回给模型或控制面的稳定错误码。
 */
public enum GoalErrorCode {
    /** 当前 Thread 仍有未完成 Goal，不能被新目标覆盖。 */
    UNFINISHED_GOAL_EXISTS,
    /** 当前 Thread 不存在 Goal。 */
    GOAL_NOT_FOUND,
    /** Goal 已被替换或 revision 已推进，调用方快照过期。 */
    STALE_GOAL_REVISION,
    /** 模型尝试写入其无权设置的 Goal 状态。 */
    MODEL_STATUS_NOT_ALLOWED
}
