package dev.infinityagent.domain.transcript;

/**
 * 定义 Provider 无关的会话条目类型。
 */
public enum TranscriptEntryType {
    /** 开发者级约束和 Runtime 注入信息。 */
    DEVELOPER,
    /**
     * 由 Runtime 生成、但在模型协议中以用户角色呈现的上下文片段。
     *
     * <p>项目指令、世界状态和中断边界属于该类型。它们不是用户的原始任务输入，
     * 也不能被提升为 Developer 权限；该区分对应 Codex 的 contextual user fragment。</p>
     */
    CONTEXT,
    /**
     * 带 Runtime 来源标识的内部上下文片段。
     *
     * <p>它在模型协议中仍采用用户角色，但审计和回放不能把它归因于用户原始输入。</p>
     */
    INTERNAL_CONTEXT,
    /** 用户原始输入或安全边界上的 Steer 输入。 */
    USER,
    /** 模型返回的普通文本。 */
    ASSISTANT_TEXT,
    /** 模型提出的工具调用。 */
    ASSISTANT_TOOL_CALL,
    /** 模型返回、需要按顺序持久化并可能回放的供应商私有状态。 */
    PROVIDER_STATE,
    /** 工具执行后回传给模型的观察结果。 */
    TOOL_RESULT
}
