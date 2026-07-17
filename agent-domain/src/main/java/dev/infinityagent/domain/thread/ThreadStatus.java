package dev.infinityagent.domain.thread;

/**
 * 定义持久化 Agent 会话的生命周期状态。
 */
public enum ThreadStatus {
    /** 会话已经创建，但尚未接收任务。 */
    CREATED,
    /** 会话当前没有活动任务，可以接收新轮次。 */
    IDLE,
    /** 会话正在执行一个活动轮次。 */
    RUNNING,
    /** 会话中的活动任务正在等待用户审批。 */
    WAITING_APPROVAL,
    /** 会话正在恢复失效租约或未完成任务。 */
    RECOVERING,
    /** 最近一次任务失败，但会话仍保留诊断信息。 */
    FAILED,
    /** 会话已被取消，不再自动接收新任务。 */
    CANCELLED,
    /** 会话已归档，属于不可恢复终态。 */
    ARCHIVED;

    /**
     * 判断会话是否已经进入不可继续执行的终态。
     *
     * @return 不再允许执行新任务时返回 {@code true}
     */
    public boolean isTerminal() {
        return this == CANCELLED || this == ARCHIVED;
    }
}
