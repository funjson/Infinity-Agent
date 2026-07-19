package dev.infinityagent.domain.tool;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 记录一次模型可见工具调用的持久化执行账本。
 */
public record ToolExecutionRecord(
        UUID id,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        int taskAttempt,
        UUID stepId,
        int callIndex,
        String callId,
        String toolName,
        String argumentsJson,
        String argumentsHash,
        String snapshotFingerprint,
        String workspaceRevision,
        String retryMode,
        ToolExecutionStatus status,
        int attempt,
        Boolean success,
        String output,
        String errorCode,
        String errorMessage,
        String failureKind,
        Instant createdAt,
        Instant updatedAt
) {
    /**
     * 校验工具执行账本的关联标识、调用顺序、派发状态、重试次数和时间戳，确保账本可以安全参与恢复判定。
     */
    public ToolExecutionRecord {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(stepId, "stepId must not be null");
        callId = requireText(callId, "callId");
        toolName = requireText(toolName, "toolName");
        argumentsJson = requireText(argumentsJson, "argumentsJson");
        argumentsHash = requireText(argumentsHash, "argumentsHash");
        snapshotFingerprint = requireText(snapshotFingerprint, "snapshotFingerprint");
        workspaceRevision = requireText(workspaceRevision, "workspaceRevision");
        retryMode = requireText(retryMode, "retryMode");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (callIndex < 0) {
            throw new IllegalArgumentException("callIndex must be non-negative");
        }
        if (taskAttempt < 1 || attempt < 1) {
            throw new IllegalArgumentException("taskAttempt and attempt must be positive");
        }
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
