package dev.infinityagent.controlplane.approval;

/**
 * 描述审批决定持久化后，同一 Task 的重新调度结果。
 */
public enum ApprovalResumeDisposition {
    /** Task 已经提交到当前控制面调度器。 */
    SCHEDULED,
    /** 当前控制面已经跟踪该 Task，无需重复提交。 */
    ALREADY_RUNNING,
    /** 其他控制面持有有效 Lease，由其继续执行。 */
    REMOTE_OWNER,
    /** 本地准入暂时不可用，持久化恢复扫描会重新认领。 */
    DEFERRED,
    /** Task 已经进入稳定终态，不再调度。 */
    TERMINAL,
    /** 取消决定已经由审批事务直接收口，不需要恢复执行。 */
    CANCELLED,
    /** 决定未生效，因此没有尝试调度。 */
    NOT_ATTEMPTED
}
