package dev.infinityagent.tool.execution;

import java.util.Objects;

/**
 * 表示模型产生的一次结构化工具调用。
 */
public record ToolCall(
        String callId,
        String toolName,
        String argumentsJson
) {
    /**
     * 校验工具调用标识、工具名称和模型生成的参数原文。
     */
    public ToolCall {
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
