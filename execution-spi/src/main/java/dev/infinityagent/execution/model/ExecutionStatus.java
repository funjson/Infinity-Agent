package dev.infinityagent.execution.model;

/**
 * 表示一次 Worker 执行从接收至收口的生命周期状态。
 */
public enum ExecutionStatus {
    /** Worker 已持久识别执行标识，但尚未启动沙箱。 */
    ACCEPTED,
    /** 沙箱已经启动，外部副作用可能已经发生。 */
    RUNNING,
    /** 执行正常完成。 */
    SUCCEEDED,
    /** 执行已经结束并返回确定失败。 */
    FAILED,
    /** 执行观察到取消并完成清理。 */
    CANCELLED,
    /** 执行超过请求时间预算并被终止。 */
    TIMED_OUT,
    /** Worker 无法确定外部副作用是否发生，需要查询或人工对账。 */
    UNKNOWN;

    /**
     * 判断状态是否已经进入不可继续推进的终态。
     *
     * @return 终态返回 {@code true}
     */
    public boolean terminal() {
        return this == SUCCEEDED
                || this == FAILED
                || this == CANCELLED
                || this == TIMED_OUT
                || this == UNKNOWN;
    }
}
