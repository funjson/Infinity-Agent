package dev.infinityagent.rollout.model;

/**
 * 定义持久化 Rollout 中可重放的记录类型。
 *
 * <p>这些类型对应 Codex 公开 Rollout 中的 SessionMeta、TurnContext、ResponseItem、
 * EventMsg、Compacted 和 rollback marker 等稳定事实。模型文本增量和工具参数增量
 * 是瞬时观察信号，不属于本枚举，因而不能被误写入 canonical Rollout。</p>
 */
public enum RolloutRecordType {
    /** 会话创建时冻结的基础元数据。 */ SESSION_META,
    /** 一次 Turn 实际使用的上下文配置。 */ TURN_CONTEXT,
    /** 已完整形成并可进入历史的模型响应项。 */ RESPONSE_ITEM,
    /** Task、Turn、工具和用户输入等生命周期事实。 */ EVENT_MESSAGE,
    /** 历史压缩后形成的替换历史事实。 */ COMPACTED,
    /** 裁剪当前模型可见历史、但不删除审计历史的回滚标记。 */ ROLLBACK_MARKER
}
