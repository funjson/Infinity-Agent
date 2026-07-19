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
    /**
     * 最终模型输出已经完整持久化，等待 Harness 收口 Step、Task、Turn 与 Thread。
     *
     * <p>该状态是 Infinity 为跨进程恢复增加的持久化检查点：它对应 Codex 已收到完整
     * sampling response、但 Turn 完成回调尚未结束的短暂窗口。恢复器遇到该状态时必须
     * 使用已经持久化的最终文本完成任务，不能再次调用模型。</p>
     */
    FINAL_READY,
    /** 模型输出和工具结果均已完整持久化。 */
    COMPLETED,
    /** 步骤因任务中断而停止。 */
    ABORTED,
    /** 步骤因不可恢复异常失败。 */
    FAILED
}
