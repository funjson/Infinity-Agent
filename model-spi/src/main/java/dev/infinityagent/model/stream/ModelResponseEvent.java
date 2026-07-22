package dev.infinityagent.model.stream;

/**
 * 定义模型线协议归一后的权威事件与瞬时观察事件共同边界。
 *
 * <p>{@link ModelStreamEvent} 只用于实时展示；{@link ModelOutputItemCompleted} 表示一个
 * 输出项已经完整形成；{@link ModelResponseCompleted} 与 {@link ModelResponseTerminated}
 * 表示本次 sampling 的终态。Runtime 必须主动拉取并按类型处理，不能把权威事件交给
 * 允许失败降级的 UI 观察器。</p>
 */
public sealed interface ModelResponseEvent permits
        ModelStreamEvent,
        ModelOutputItemCompleted,
        ModelResponseCompleted,
        ModelResponseTerminated {

    /**
     * 返回事件所属的模型调用上下文。
     *
     * @return 模型流上下文
     */
    ModelStreamContext context();

    /**
     * 返回当前模型尝试内单调递增的事件序号。
     *
     * @return 非负事件序号
     */
    long sequence();
}
