package dev.infinityagent.compaction.model;

/**
 * 标识上下文压缩由本地模型摘要还是产品侧远端压缩端点完成。
 */
public enum CompactionMode {
    /** 使用普通模型采样生成结构化上下文摘要。 */
    LOCAL,
    /** 使用供应商明确提供的原生压缩端点生成 Replacement History。 */
    REMOTE
}
