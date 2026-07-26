package dev.infinityagent.memory.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 保存阶段二整合后的长期记忆及其来源。
 */
public record MemoryDocument(
        UUID memoryId,
        String title,
        String summary,
        String detail,
        List<String> sourceCitations,
        MemoryDocumentStatus status,
        long revision,
        Instant updatedAt
) {
    /** 校验记忆正文、来源和修订。 */
    public MemoryDocument {
        Objects.requireNonNull(memoryId, "memoryId 不能为空");
        title = requireText(title, "title");
        summary = requireText(summary, "summary");
        detail = requireText(detail, "detail");
        sourceCitations = List.copyOf(Objects.requireNonNull(
                sourceCitations,
                "sourceCitations 不能为空"
        ));
        Objects.requireNonNull(status, "status 不能为空");
        Objects.requireNonNull(updatedAt, "updatedAt 不能为空");
        if (sourceCitations.isEmpty() || revision < 1) {
            throw new IllegalArgumentException("记忆必须包含来源且 revision 为正数");
        }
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
