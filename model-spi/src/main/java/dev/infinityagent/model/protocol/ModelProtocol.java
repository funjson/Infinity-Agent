package dev.infinityagent.model.protocol;

/**
 * 定义模型供应商适配器使用的外部线协议。
 */
public enum ModelProtocol {
    /** OpenAI Responses API 协议。 */
    OPENAI_RESPONSES,
    /** OpenAI Chat Completions 兼容协议。 */
    OPENAI_CHAT_COMPLETIONS,
    /** 仅用于确定性测试的本地假模型协议。 */
    FAKE
}
