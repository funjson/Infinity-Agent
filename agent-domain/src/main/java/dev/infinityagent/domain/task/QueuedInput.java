package dev.infinityagent.domain.task;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示等待在安全采样边界注入当前轮次的用户 Steer 输入。
 */
public record QueuedInput(
        long sequence,
        UUID publicId,
        UUID threadId,
        UUID targetTurnId,
        String content,
        boolean triggerTurn,
        Instant createdAt
) {
    /**
     * 校验待注入输入的顺序号、目标轮次、正文和创建时间。
     */
    public QueuedInput {
        Objects.requireNonNull(publicId, "publicId must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        content = requireText(content, "content");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence must be non-negative");
        }
    }

    /**
     * 校验文本参数非空且去除首尾空白，校验失败时使用字段名称构造稳定异常。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return normalized;
    }
}
