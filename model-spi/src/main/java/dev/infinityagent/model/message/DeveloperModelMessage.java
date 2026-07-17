package dev.infinityagent.model.message;

import java.util.Objects;

/**
 * 表示优先级高于普通用户输入的开发者指令。
 */
public record DeveloperModelMessage(String content) implements ModelMessage {
    /**
     * 校验开发者消息正文，避免把空指令写入模型上下文。
     */
    public DeveloperModelMessage {
        Objects.requireNonNull(content, "content must not be null");
    }
    /**
     * 返回开发者角色，使该消息按高优先级指令参与模型请求。
     */
    @Override
    public ModelRole role() {
        return ModelRole.DEVELOPER;
    }
}
