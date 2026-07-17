package dev.infinityagent.model.message;

import java.util.Objects;

/**
 * 表示发送给模型的用户消息。
 */
public record UserModelMessage(String content) implements ModelMessage {
    /**
     * 校验用户消息正文，避免把空输入写入模型上下文。
     */
    public UserModelMessage {
        Objects.requireNonNull(content, "content must not be null");
    }
    /**
     * 返回用户角色，使用户输入保持正确的模型消息优先级。
     */
    @Override
    public ModelRole role() {
        return ModelRole.USER;
    }
}
