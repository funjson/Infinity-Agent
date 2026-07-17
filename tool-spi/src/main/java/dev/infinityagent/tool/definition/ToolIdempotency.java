package dev.infinityagent.tool.definition;

/**
 * 定义终态未知时工具是否允许自动重放。
 */
public enum ToolIdempotency {
    /** 重复执行同一调用不会产生额外外部副作用。 */
    IDEMPOTENT,
    /** 只有目标系统识别稳定幂等键时才允许重试。 */
    RETRYABLE_WITH_KEY,
    /** Runtime 必须停止并进入人工对账，不能自动重试。 */
    NON_IDEMPOTENT
}
