package dev.infinityagent.domain.task;

import dev.infinityagent.domain.turn.TurnInputKind;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示等待在安全采样边界注入当前轮次的持久化 Steer 输入。
 *
 * <p>{@code targetTaskId} 与 {@code taskAttempt} 共同构成输入的执行归属。任务恢复后
 * attempt 会递增，旧执行器不能再认领或确认该输入，从而避免失效 Lease Owner 把
 * 新执行器的输入错误标记为已消费。</p>
 */
public record QueuedInput(
        long sequence,
        UUID publicId,
        UUID threadId,
        UUID targetTurnId,
        UUID targetTaskId,
        int taskAttempt,
        TurnInputKind inputKind,
        String content,
        boolean triggerTurn,
        InputStatus status,
        Instant claimedAt,
        Instant appliedAt,
        Instant createdAt
) {
    /**
     * 校验待注入输入的顺序号、目标轮次、正文和创建时间。
     */
    public QueuedInput {
        Objects.requireNonNull(publicId, "publicId must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(targetTurnId, "targetTurnId must not be null");
        Objects.requireNonNull(targetTaskId, "targetTaskId must not be null");
        Objects.requireNonNull(inputKind, "inputKind must not be null");
        content = requireText(content, "content");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence must be non-negative");
        }
        if (taskAttempt < 1) {
            throw new IllegalArgumentException("taskAttempt must be positive");
        }
        if (status == InputStatus.PENDING && (claimedAt != null || appliedAt != null)) {
            throw new IllegalArgumentException("pending input cannot have claim/apply timestamps");
        }
        if (status == InputStatus.CLAIMED && (claimedAt == null || appliedAt != null)) {
            throw new IllegalArgumentException("claimed input requires only claimedAt");
        }
        if (status == InputStatus.APPLIED && (claimedAt == null || appliedAt == null)) {
            throw new IllegalArgumentException("applied input requires claim/apply timestamps");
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
