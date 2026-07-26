package dev.infinityagent.appserver.protocol;

import java.util.Objects;
import java.util.UUID;

/**
 * 描述读取一个 Thread 及其最近 Item 的请求。
 *
 * @param threadId Thread 标识
 * @param afterSequence 只返回该持久化序号之后的 Item
 */
public record ThreadReadParams(UUID threadId, long afterSequence) {
    /** 校验 Thread 标识和非负游标。 */
    public ThreadReadParams {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        if (afterSequence < 0) {
            throw new IllegalArgumentException("afterSequence 不能为负数");
        }
    }
}
