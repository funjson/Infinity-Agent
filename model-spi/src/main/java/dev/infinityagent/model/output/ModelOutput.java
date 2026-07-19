package dev.infinityagent.model.output;

/**
 * 定义一次模型采样产生的统一输出项。
 */
public sealed interface ModelOutput permits ModelTextOutput, ModelToolCallOutput, ModelProviderStateOutput {
}
