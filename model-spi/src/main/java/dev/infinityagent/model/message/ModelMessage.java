package dev.infinityagent.model.message;

import dev.infinityagent.model.ModelGateway;
/**
 * 定义 Provider 无关的模型输入消息。
 */
public sealed interface ModelMessage
        permits DeveloperModelMessage,
                UserModelMessage,
                AssistantTextMessage,
                AssistantToolCallMessage,
                ProviderStateMessage,
                ToolResultMessage {

    /**
     * 返回模型消息的标准化角色。
     */
    ModelRole role();
}
