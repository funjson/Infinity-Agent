package dev.infinityagent.appserver.protocol;

import java.util.Objects;
import java.util.UUID;

/**
 * 描述在现有 Thread 中启动一个普通 Turn 的文本输入。
 *
 * @param threadId Thread 标识
 * @param text 用户正文
 */
public record TurnStartParams(UUID threadId, String text) {
    /** 保留用户原始空白，但拒绝空白输入。 */
    public TurnStartParams {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(text, "text 不能为空");
        if (text.isBlank()) {
            throw new IllegalArgumentException("text 不能为空白");
        }
    }
}
