package dev.infinityagent.model.info;

/**
 * 描述某个具体模型在一次 Turn 中可以稳定使用的能力。
 *
 * <p>该对象对应 Codex {@code ModelInfo} 中与请求编译有关的能力开关。能力属于模型，
 * 不能从供应商连接配置或 Runtime 的本地工具并发策略推断。</p>
 *
 * @param functionTools 是否支持函数工具调用
 * @param parallelToolCalls 是否支持在线协议中声明并行工具调用
 * @param strictToolSchema 是否支持严格工具参数结构
 * @param reasoningStateReplay 是否支持并要求回放不透明推理状态
 */
public record ModelCapabilities(
        boolean functionTools,
        boolean parallelToolCalls,
        boolean strictToolSchema,
        boolean reasoningStateReplay
) {
    /**
     * 返回面向未知兼容服务的保守能力集合。
     *
     * @return 仅启用基础函数工具调用的能力集合
     */
    public static ModelCapabilities compatibleDefault() {
        return new ModelCapabilities(true, false, false, false);
    }
}
