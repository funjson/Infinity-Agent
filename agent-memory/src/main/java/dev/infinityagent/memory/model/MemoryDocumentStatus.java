package dev.infinityagent.memory.model;

/**
 * 定义长期记忆文档的时效状态。
 */
public enum MemoryDocumentStatus {
    /** 可被摘要、搜索和读取路径使用。 */ ACTIVE,
    /** 内容可能过期，读取时必须先重新验证。 */ STALE,
    /** 已被新证据替代，不再进入模型上下文。 */ RETIRED
}
