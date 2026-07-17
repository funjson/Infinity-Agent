package dev.infinityagent.model.output;

import java.util.Objects;

/**
 * 表示模型返回的结构化工具调用输出。
 */
public record ModelToolCallOutput(
        String callId,
        String toolName,
        String argumentsJson
) implements ModelOutput {
    /**
     * 校验模型输出的工具调用标识、工具名称和参数原文。
     */
    public ModelToolCallOutput {
        callId = requireText(callId, "callId");
        toolName = requireText(toolName, "toolName");
        argumentsJson = requireText(argumentsJson, "argumentsJson");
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
