package dev.infinityagent.domain.tool;

/**
 * 定义工具调用从计划、派发到终态的持久化状态。
 *
 * <p>{@link #UNKNOWN} 是恢复语义的一部分：进程崩溃后，控制面可能确认命令已经派发，
 * 但无法判断外部副作用是否真正完成。</p>
 */
public enum ToolExecutionStatus {
    /** 工具调用已经持久化，但尚未跨过派发边界。 */
    PLANNED,
    /** 工具已经跨过派发边界，真实执行可能已经开始。 */
    RUNNING,
    /** 工具成功完成并保存了结果。 */
    SUCCEEDED,
    /** 工具失败并保存了稳定失败结果。 */
    FAILED,
    /** 工具在派发前或可确认无副作用时被取消。 */
    ABORTED,
    /** 无法确认工具副作用是否发生，不能直接重试非幂等调用。 */
    UNKNOWN
}
