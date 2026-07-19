package dev.infinityagent.model.openai.config;

/**
 * 定义 Chat Completions 请求使用的输出 Token 上限字段。
 */
public enum ChatTokenLimitField {
    /** 使用兼容服务普遍支持的 max_tokens 字段。 */
    MAX_TOKENS,
    /** 仅在供应商明确支持时使用 max_completion_tokens 字段。 */
    MAX_COMPLETION_TOKENS
}
