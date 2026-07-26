package dev.infinityagent.policy.approval;

/**
 * 定义用户对待审批工具调用作出的决定。
 */
public enum ApprovalOutcome {
    /** 允许在既有 Sandbox 约束内继续派发。 */
    APPROVE,
    /** 拒绝当前操作，并把拒绝作为模型可见工具结果继续 Turn。 */
    DECLINE,
    /** 取消当前审批及其所属 Turn。 */
    CANCEL
}
