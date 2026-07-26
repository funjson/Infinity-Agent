package dev.infinityagent.policy.approval;

/**
 * 定义审批通过后授权可以复用的范围。
 */
public enum ApprovalScope {
    /** 仅允许当前工具调用。 */
    CALL,
    /** 允许当前 Turn 内具有相同审批键的调用。 */
    TURN,
    /** 允许当前 Session 内具有相同审批键的调用。 */
    SESSION
}
