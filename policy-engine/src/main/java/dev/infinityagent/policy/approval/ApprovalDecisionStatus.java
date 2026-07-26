package dev.infinityagent.policy.approval;

/**
 * 描述持久化端口应用审批决定的幂等结果。
 */
public enum ApprovalDecisionStatus {
    /** 首次成功写入决定。 */
    APPLIED,
    /** 同一请求已经存在完全相同的决定。 */
    ALREADY_APPLIED,
    /** 请求不存在或已被清理。 */
    REQUEST_NOT_FOUND,
    /** 请求已存在不同决定，当前写入被拒绝。 */
    CONFLICT,
    /** 请求绑定的 Task Attempt 已失效，旧执行者不能恢复任务。 */
    STALE_ATTEMPT
}
