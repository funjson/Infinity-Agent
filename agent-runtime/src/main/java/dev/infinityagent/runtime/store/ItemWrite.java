package dev.infinityagent.runtime.store;

import dev.infinityagent.domain.transcript.AgentItemType;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** 描述一次待追加的 Runtime 生命周期 Item 写入。 */
public record ItemWrite(
        UUID publicId,
        AgentItemType type,
        String payload,
        Instant createdAt
) {
    /** 校验生命周期事件的稳定标识、类型、载荷和时间。 */
    public ItemWrite {
        Objects.requireNonNull(publicId, "publicId must not be null");
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(payload, "payload must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }
}
