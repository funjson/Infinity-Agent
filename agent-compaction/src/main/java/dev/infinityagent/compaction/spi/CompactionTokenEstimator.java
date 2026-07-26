package dev.infinityagent.compaction.spi;

import dev.infinityagent.domain.transcript.TranscriptEntry;

import java.util.List;
import java.util.Objects;

/**
 * 估算模型历史 Token，用于在供应商 tokenizer 不可用时做保守预算。
 */
@FunctionalInterface
public interface CompactionTokenEstimator {
    /**
     * 估算历史条目总 Token。
     *
     * @param entries 模型可见历史
     * @return 非负估算值
     */
    int estimate(List<TranscriptEntry> entries);

    /**
     * 返回以 UTF-16 字符数和消息固定开销计算的保守估算器。
     *
     * @return 默认估算器
     */
    static CompactionTokenEstimator conservative() {
        return entries -> {
            Objects.requireNonNull(entries, "entries 不能为空");
            long estimated = 0;
            for (TranscriptEntry entry : entries) {
                // 中文和代码的 token/字符比例波动较大，三字符一个 Token 加消息开销
                // 比四字符经验值更保守，宁可提前压缩也不能超过模型硬窗口。
                estimated += Math.max(1, (entry.content().length() + 2L) / 3L) + 12L;
            }
            return (int) Math.min(Integer.MAX_VALUE, estimated);
        };
    }
}
