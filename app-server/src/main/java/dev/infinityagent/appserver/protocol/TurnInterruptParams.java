package dev.infinityagent.appserver.protocol;

import java.util.Objects;
import java.util.UUID;

/**
 * 描述中断指定活动 Turn 的请求。
 *
 * @param threadId Thread 标识
 * @param turnId 客户端期望中断的 Turn
 */
public record TurnInterruptParams(UUID threadId, UUID turnId) {
    /** 校验 Thread 与 Turn 围栏。 */
    public TurnInterruptParams {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
    }
}
