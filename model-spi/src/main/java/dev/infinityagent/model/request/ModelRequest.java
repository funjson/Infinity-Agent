package dev.infinityagent.model.request;

import dev.infinityagent.model.message.ModelMessage;
import dev.infinityagent.domain.model.ModelRef;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 封装一次 Provider 无关的模型采样请求。
 */
public record ModelRequest(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        UUID stepId,
        int stepNumber,
        int attempt,
        String snapshotFingerprint,
        ModelRef modelRef,
        List<ModelMessage> messages,
        List<ModelToolDefinition> tools,
        boolean parallelToolCalls,
        int maxOutputTokens
) {
    /**
     * 校验模型请求的关联标识、步骤信息、快照指纹、消息、工具目录和输出预算。
     */
    public ModelRequest {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(stepId, "stepId must not be null");
        snapshotFingerprint = requireText(snapshotFingerprint, "snapshotFingerprint");
        Objects.requireNonNull(modelRef, "modelRef must not be null");
        messages = List.copyOf(Objects.requireNonNull(messages, "messages must not be null"));
        tools = List.copyOf(Objects.requireNonNull(tools, "tools must not be null"));
        if (stepNumber < 1 || attempt < 1 || maxOutputTokens < 1) {
            throw new IllegalArgumentException("stepNumber, attempt and maxOutputTokens must be positive");
        }
    }
    /**
     * 基于当前请求创建重试次数更新后的不可变副本，并保留同一步骤快照。
     */
    public ModelRequest withAttempt(int nextAttempt) {
        return new ModelRequest(
                threadId, turnId, taskId, stepId, stepNumber, nextAttempt, snapshotFingerprint,
                modelRef, messages, tools, parallelToolCalls, maxOutputTokens
        );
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
