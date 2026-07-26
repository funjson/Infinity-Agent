package dev.infinityagent.compaction.model;

import java.util.Objects;

/**
 * 表示压缩器完成后返回的摘要和实际执行模式。
 *
 * @param summary 可作为 Replacement History 首项的摘要
 * @param mode 实际压缩模式
 */
public record CompactionResult(String summary, CompactionMode mode) {
    /** 校验摘要和模式。 */
    public CompactionResult {
        Objects.requireNonNull(mode, "mode 不能为空");
        Objects.requireNonNull(summary, "summary 不能为空");
        summary = summary.strip();
        if (summary.isEmpty()) {
            throw new IllegalArgumentException("压缩摘要不能为空");
        }
    }
}
