package dev.infinityagent.model.output;

/**
 * 定义模型采样结束的 Provider 无关原因。
 */
public enum ModelStopReason {
    /** 模型给出最终文本，当前轮次可以结束。 */ FINAL,
    /** 模型提出工具调用，需要继续下一次采样。 */ TOOL_CALLS,
    /** 模型达到最大输出限制。 */ MAX_OUTPUT,
    /** 模型端报告采样失败。 */ FAILED
}
