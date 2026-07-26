package dev.infinityagent.collaboration;

/**
 * 表示根 Agent 树中一个子代理的可观察生命周期。
 */
public enum SubagentStatus {
    /** 已完成持久化预留，尚未提交首个 Turn。 */
    CREATED,
    /** 已提交首个 Turn，可能正在执行或等待调度容量。 */
    RUNNING,
    /** 当前没有活动 Turn，仍可接收后续任务。 */
    IDLE,
    /** 最近一次任务正常完成。 */
    COMPLETED,
    /** 最近一次任务失败，Agent 仍保留在树中供检查或重试。 */
    FAILED,
    /** 当前 Turn 已被中断，Agent 仍可接收后续任务。 */
    INTERRUPTED
}
