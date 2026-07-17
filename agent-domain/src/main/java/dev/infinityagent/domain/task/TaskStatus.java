package dev.infinityagent.domain.task;

/**
 * 定义持久化 Agent 任务的完整生命周期状态。
 */
public enum TaskStatus {
    /** 任务已经创建，但尚未进入本地调度器。 */
    CREATED,
    /** 任务已经获得准入资格并等待执行。 */
    QUEUED,
    /** 任务由有效租约拥有者执行。 */
    RUNNING,
    /** 任务正在恢复历史步骤和工具账本。 */
    RECOVERING,
    /** 已收到中断请求，正在等待协作式退出或强制终止。 */
    INTERRUPTING,
    /** 任务暂停在审批边界，等待外部决定。 */
    WAITING_APPROVAL,
    /** 任务正常完成。 */
    COMPLETED,
    /** 任务已经中断并完成清理。 */
    ABORTED,
    /** 工具副作用终态未知，必须人工对账。 */
    RECONCILIATION_REQUIRED,
    /** 任务因不可恢复异常失败。 */
    FAILED,
    /** 任务在真正开始执行前被取消。 */
    CANCELLED;

    /**
     * 判断任务是否已经进入不可再变化的业务终态。
     *
     * @return 已进入终态时返回 {@code true}
     */
    public boolean isTerminal() {
        return this == COMPLETED
                || this == ABORTED
                || this == RECONCILIATION_REQUIRED
                || this == FAILED
                || this == CANCELLED;
    }

    /**
     * 判断进程重启后是否需要重新检查该任务。
     *
     * @return 可能遗留租约、步骤或工具执行时返回 {@code true}
     */
    public boolean mayNeedRestartRecovery() {
        return this == QUEUED || this == RUNNING || this == RECOVERING || this == INTERRUPTING;
    }
}
