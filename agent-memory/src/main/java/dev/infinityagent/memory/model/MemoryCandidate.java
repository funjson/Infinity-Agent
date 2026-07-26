package dev.infinityagent.memory.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示一个可租约认领的 Rollout 记忆候选。
 */
public record MemoryCandidate(
        UUID candidateId,
        UUID threadId,
        UUID taskId,
        MemoryCandidateStatus status,
        int attempt,
        String leaseOwner,
        Instant leaseExpiresAt,
        MemoryExtraction extraction,
        Instant createdAt,
        Instant updatedAt
) {
    /** 校验候选关联、状态和租约字段。 */
    public MemoryCandidate {
        Objects.requireNonNull(candidateId, "candidateId 不能为空");
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(status, "status 不能为空");
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
        Objects.requireNonNull(updatedAt, "updatedAt 不能为空");
        if (attempt < 0) {
            throw new IllegalArgumentException("attempt 不能为负数");
        }
        if (status == MemoryCandidateStatus.CLAIMED
                && (leaseOwner == null || leaseOwner.isBlank() || leaseExpiresAt == null)) {
            throw new IllegalArgumentException("CLAIMED 候选必须携带租约");
        }
        if ((status == MemoryCandidateStatus.EXTRACTED
                || status == MemoryCandidateStatus.CONSOLIDATED) && extraction == null) {
            throw new IllegalArgumentException("已提取候选必须携带结构化输出");
        }
    }
}
