package dev.infinityagent.store.mysql.repository;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示已经与 Agent Item 同事务提交、等待至少一次投递的安全 Outbox 记录。
 *
 * @param eventId Agent Item 公共事件标识
 * @param threadId Thread 标识
 * @param itemSequence 客户端安全 Item sequence
 * @param deliveryAttempt 当前投递尝试次数
 * @param availableAt 最早可投递时间
 */
public record OutboxEvent(
        UUID eventId,
        UUID threadId,
        long itemSequence,
        int deliveryAttempt,
        Instant availableAt
) {
    /** 校验 Outbox 关联与尝试计数。 */
    public OutboxEvent {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(availableAt, "availableAt must not be null");
        if (itemSequence <= 0 || deliveryAttempt < 1) {
            throw new IllegalArgumentException("Invalid Outbox sequence or attempt");
        }
    }
}
