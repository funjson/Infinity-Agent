package dev.infinityagent.tool.definition;

/**
 * 定义工具在同一步骤内采用共享并行还是全局排他执行。
 */
public enum ToolParallelism {
    /** 可以与其他并行安全工具重叠执行。 */
    PARALLEL_SAFE,
    /** 必须等待其他工具结束，并独占当前步骤的执行栅栏。 */
    EXCLUSIVE
}
