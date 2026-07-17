package dev.infinityagent.domain.transcript;

/**
 * 定义 Provider 无关的会话条目类型。
 */
public enum TranscriptEntryType {
    /** 开发者级约束和 Runtime 注入信息。 */
    DEVELOPER,
    /** 用户原始输入或安全边界上的 Steer 输入。 */
    USER,
    /** 模型返回的普通文本。 */
    ASSISTANT_TEXT,
    /** 模型提出的工具调用。 */
    ASSISTANT_TOOL_CALL,
    /** 工具执行后回传给模型的观察结果。 */
    TOOL_RESULT
}
