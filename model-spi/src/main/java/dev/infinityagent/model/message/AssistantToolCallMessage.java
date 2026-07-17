package dev.infinityagent.model.message;

import java.util.Objects;

/**
 * 表示模型请求执行工具的消息。
 */
public record AssistantToolCallMessage(
        String callId,
        String toolName,
        String argumentsJson
) implements ModelMessage {
    /**
     * 校验助手工具调用消息的调用标识、工具名称和参数原文。
     */
    public AssistantToolCallMessage {
        callId = requireText(callId, "callId");
        toolName = requireText(toolName, "toolName");
        argumentsJson = requireText(argumentsJson, "argumentsJson");
    }
    /**
     * 返回助手角色，使工具调用作为助手输出参与后续上下文重建。
     */
    @Override
    public ModelRole role() {
        return ModelRole.ASSISTANT;
    }

    /**
     * 校验文本参数非空且去除首尾空白，校验失败时使用字段名称构造稳定异常。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return normalized;
    }
}
