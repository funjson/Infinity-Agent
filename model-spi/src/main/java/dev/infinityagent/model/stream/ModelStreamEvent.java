package dev.infinityagent.model.stream;

/**
 * 定义模型供应商流式协议归一后的观察事件。
 *
 * <p>事件只用于实时展示和可观测性，不是会话事实来源。权威的完整输出项和 sampling
 * 终态分别使用 {@link ModelOutputItemCompleted} 与 {@link ModelResponseCompleted}。瞬时
 * 索引只在同一种事件及当前线协议内用于分区；兼容 Chat 的增量索引不等同于流结束后
 * 合成完成项的索引。</p>
 */
public sealed interface ModelStreamEvent extends ModelResponseEvent permits
        ModelTextDelta,
        ModelToolArgumentsDelta {
}
