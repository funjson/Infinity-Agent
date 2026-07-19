package dev.infinityagent.model.output;

/**
 * 定义模型采样结束的 Provider 无关原因。
 */
public enum ModelStopReason {
    /** 模型给出最终文本，当前轮次可以结束。 */ FINAL,
    /** 模型提出工具调用，需要继续下一次采样。 */ TOOL_CALLS,
    /**
     * 模型达到最大输出限制，响应不完整。
     *
     * <p>Runtime 可以保存已经完成的文本和 Provider State，但不得执行该响应中的工具，
     * 也不得把该停止原因当作可自动重试的传输错误。</p>
     */
    MAX_OUTPUT,
    /**
     * 模型供应商明确报告当前响应失败。
     *
     * <p>该值表示供应商已经返回终止裁决；已完成输出仍可用于审计和诊断，但当前 Step
     * 必须失败，同一响应里的工具不得进入派发边界。</p>
     */
    FAILED
}
