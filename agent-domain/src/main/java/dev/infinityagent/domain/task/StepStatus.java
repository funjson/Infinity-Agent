package dev.infinityagent.domain.task;

/**
 * 定义模型采样步骤及其工具批次的生命周期状态。
 */
public enum StepStatus {
    /** 步骤已持久化，但尚未调用模型。 */
    CREATED,
    /** 正在执行模型采样。 */
    MODEL_RUNNING,
    /** 模型已经返回工具调用，正在执行工具批次。 */
    TOOLS_RUNNING,
    /** 模型输出和工具结果均已完整持久化。 */
    COMPLETED,
    /** 步骤因任务中断而停止。 */
    ABORTED,
    /** 步骤因不可恢复异常失败。 */
    FAILED
}
