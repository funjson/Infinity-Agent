package dev.infinityagent.appserver.protocol;

import java.util.Objects;
import java.util.UUID;

/**
 * 描述 Thread 事件订阅及断线恢复游标。
 *
 * @param threadId Thread 标识
 * @param afterSequence 客户端最后确认的持久化 Item 序号
 */
public record ThreadSubscriptionParams(UUID threadId, long afterSequence) {
    /** 校验订阅标识和游标。 */
    public ThreadSubscriptionParams {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        if (afterSequence < 0) {
            throw new IllegalArgumentException("afterSequence 不能为负数");
        }
    }
}
