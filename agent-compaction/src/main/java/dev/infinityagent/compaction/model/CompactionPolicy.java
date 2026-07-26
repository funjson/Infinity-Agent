package dev.infinityagent.compaction.model;

/**
 * 定义自动上下文压缩的预算和失败策略。
 *
 * @param maximumContextTokens 模型上下文硬预算
 * @param triggerTokens 自动压缩触发阈值
 * @param retainRecentEntries 压缩后至少保留的最近条目数
 * @param maximumSummaryCharacters 摘要最大字符数
 * @param maximumAttempts 压缩器最大调用次数
 */
public record CompactionPolicy(
        int maximumContextTokens,
        int triggerTokens,
        int retainRecentEntries,
        int maximumSummaryCharacters,
        int maximumAttempts
) {
    /** 校验触发阈值、保留窗口和重试预算。 */
    public CompactionPolicy {
        if (maximumContextTokens < 1 || triggerTokens < 1
                || triggerTokens >= maximumContextTokens) {
            throw new IllegalArgumentException("压缩阈值必须为正数且小于上下文硬预算");
        }
        if (retainRecentEntries < 2 || maximumSummaryCharacters < 256
                || maximumAttempts < 1) {
            throw new IllegalArgumentException("压缩尾部、摘要和尝试预算非法");
        }
    }

    /** 返回适合通用模型上下文的保守默认配置。 */
    public static CompactionPolicy defaults() {
        return new CompactionPolicy(128_000, 96_000, 12, 24_000, 2);
    }
}
