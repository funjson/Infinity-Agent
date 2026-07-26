package dev.infinityagent.domain.turn;

/**
 * 区分一次 Turn 的初始输入来自真实用户，还是 Runtime 生成的内部上下文。
 *
 * <p>Codex Goal continuation 使用带固定来源标识的 contextual user fragment，虽然在
 * 模型协议中仍以用户角色呈现，但不能记成用户亲自发送的消息。Infinity 使用该枚举保留
 * 相同的信任边界和回放语义。</p>
 */
public enum TurnInputKind {
    /** 用户通过公开 API 明确提交的原始输入。 */
    USER,
    /** Runtime 扩展生成的上下文片段，例如活动 Goal 的空闲续跑提示。 */
    INTERNAL_CONTEXT
}
