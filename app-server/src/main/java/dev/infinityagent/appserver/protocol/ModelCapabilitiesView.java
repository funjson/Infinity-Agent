package dev.infinityagent.appserver.protocol;

/**
 * 描述客户端选择模型时可安全展示的能力开关。
 *
 * @param functionTools 是否支持函数工具
 * @param parallelToolCalls 是否支持并行工具调用协议
 * @param strictToolSchema 是否支持严格工具结构
 * @param reasoningStateReplay 是否支持推理状态回放
 */
public record ModelCapabilitiesView(
        boolean functionTools,
        boolean parallelToolCalls,
        boolean strictToolSchema,
        boolean reasoningStateReplay
) {
}
