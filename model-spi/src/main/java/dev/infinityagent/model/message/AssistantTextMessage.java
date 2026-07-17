package dev.infinityagent.model.message;

import java.util.Objects;

/**
 * 表示模型已经完成的普通文本消息。
 */
public record AssistantTextMessage(String content) implements ModelMessage {
    /**
     * 校验助手文本消息正文，避免生成不可重放的空记录。
     */
    public AssistantTextMessage {
        Objects.requireNonNull(content, "content must not be null");
    }
    /**
     * 返回助手角色，使文本输出作为模型历史的一部分被重放。
     */
    @Override
    public ModelRole role() {
        return ModelRole.ASSISTANT;
    }
}
