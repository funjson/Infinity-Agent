package dev.infinityagent.domain.turn;

/**
 * 定义单个 Agent 轮次的生命周期状态。
 */
public enum TurnStatus {
    /** 轮次已经创建，尚未进入调度队列。 */
    CREATED,
    /** 轮次已经进入调度队列。 */
    QUEUED,
    /** 轮次正在执行模型或工具步骤。 */
    RUNNING,
    /** 轮次正在等待用户审批。 */
    WAITING_APPROVAL,
    /** 轮次正在根据持久化状态进行恢复。 */
    RECOVERING,
    /** 轮次正常结束并产生最终响应。 */
    COMPLETED,
    /** 轮次被中断并已写入中断标记。 */
    ABORTED,
    /** 轮次存在未知外部副作用，需要人工对账。 */
    RECONCILIATION_REQUIRED,
    /** 轮次因不可恢复异常而失败。 */
    FAILED,
    /** 轮次在执行前被取消。 */
    CANCELLED;

    /**
     * 判断轮次是否已经到达持久化终态。
     *
     * @return 已经结束时返回 {@code true}
     */
    public boolean isTerminal() {
        return this == COMPLETED
                || this == ABORTED
                || this == RECONCILIATION_REQUIRED
                || this == FAILED
                || this == CANCELLED;
    }
}
