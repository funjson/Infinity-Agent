package dev.infinityagent.appserver.protocol;

import java.util.List;
import java.util.Objects;

/**
 * 返回 Thread 当前摘要和游标之后的持久化 Item。
 *
 * @param thread Thread 摘要
 * @param turns 有序 Turn
 * @param items 有序 Item
 */
public record ThreadReadResult(
        ThreadView thread,
        List<TurnView> turns,
        List<AgentItemView> items
) {
    /** 固化 Item 顺序，避免响应发送期间被修改。 */
    public ThreadReadResult {
        Objects.requireNonNull(thread, "thread 不能为空");
        turns = List.copyOf(Objects.requireNonNull(turns, "turns 不能为空"));
        items = List.copyOf(Objects.requireNonNull(items, "items 不能为空"));
    }
}
