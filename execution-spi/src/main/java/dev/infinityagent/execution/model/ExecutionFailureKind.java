package dev.infinityagent.execution.model;

/**
 * 对执行失败进行稳定分类，避免上层依赖 Docker 或操作系统错误正文。
 */
public enum ExecutionFailureKind {
    /** 请求参数或沙箱配置不合法，不能重试。 */
    INVALID_REQUEST,
    /** 逻辑工作区没有在 Worker 登记。 */
    UNKNOWN_WORKSPACE,
    /** 沙箱策略拒绝了所需能力。 */
    SANDBOX_DENIED,
    /** Worker 或 Docker 传输链路失败。 */
    TRANSPORT,
    /** 沙箱内程序返回非零退出码。 */
    PROCESS_EXIT,
    /** 执行超过时间预算。 */
    TIMEOUT,
    /** 执行被调用方取消。 */
    CANCELLED,
    /** 执行结果无法确认。 */
    UNKNOWN
}
