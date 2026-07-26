package dev.infinityagent.memory.model;

import java.util.Objects;

/**
 * 保存阶段一针对单个 Rollout 产生的结构化记忆候选。
 *
 * @param rawMemory 可供阶段二整合的详细事实
 * @param rolloutSummary Rollout 的短摘要
 * @param rolloutSlug 稳定、可读的来源别名
 * @param sourceCitation canonical Rollout 来源引用
 */
public record MemoryExtraction(
        String rawMemory,
        String rolloutSummary,
        String rolloutSlug,
        String sourceCitation
) {
    /** 校验阶段一结构化输出。 */
    public MemoryExtraction {
        rawMemory = requireText(rawMemory, "rawMemory");
        rolloutSummary = requireText(rolloutSummary, "rolloutSummary");
        rolloutSlug = requireText(rolloutSlug, "rolloutSlug");
        sourceCitation = requireText(sourceCitation, "sourceCitation");
    }

    /** 校验普通文本字段。 */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
