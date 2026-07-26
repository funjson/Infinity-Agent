package dev.infinityagent.appserver.protocol;

import java.util.Objects;
import java.util.UUID;

/**
 * 描述向客户端已经观察到的活动 Turn 注入 Steer 输入。
 *
 * @param threadId Thread 标识
 * @param expectedTurnId 客户端期望的活动 Turn
 * @param messageId 客户端幂等消息标识
 * @param text 用户正文
 */
public record TurnSteerParams(
        UUID threadId,
        UUID expectedTurnId,
        UUID messageId,
        String text
) {
    /** 校验 Steer 围栏和用户正文。 */
    public TurnSteerParams {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(expectedTurnId, "expectedTurnId 不能为空");
        Objects.requireNonNull(messageId, "messageId 不能为空");
        Objects.requireNonNull(text, "text 不能为空");
        if (text.isBlank()) {
            throw new IllegalArgumentException("text 不能为空白");
        }
    }
}
