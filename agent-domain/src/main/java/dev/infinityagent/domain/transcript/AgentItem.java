package dev.infinityagent.domain.transcript;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示面向客户端、审计和故障诊断的追加式生命周期事件。
 */
public record AgentItem(
        long sequence,
        UUID publicId,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        UUID stepId,
        AgentItemType type,
        String payload,
        Instant createdAt
) {
    /**
     * 校验生命周期事件的顺序号、关联标识、事件类型和安全载荷。
     */
    public AgentItem {
        Objects.requireNonNull(publicId, "publicId must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(payload, "payload must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence must be non-negative");
        }
    }
}
