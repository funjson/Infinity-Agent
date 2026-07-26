package dev.infinityagent.execution.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 表示 Worker 已经接受稳定执行标识的持久化派发回执。
 */
public record ExecutionReceipt(
        String executionId,
        ExecutionStatus status,
        String workerId,
        String sandboxProfileFingerprint,
        Instant acceptedAt
) {
    /**
     * 校验回执字段。
     *
     * <p>首次派发通常返回 ACCEPTED 或 RUNNING；同一 executionId 在完成后重试派发时，
     * Worker 会返回已有终态而不是重复产生副作用。</p>
     */
    public ExecutionReceipt {
        executionId = requireText(executionId, "executionId");
        Objects.requireNonNull(status, "status 不能为空");
        workerId = requireText(workerId, "workerId");
        sandboxProfileFingerprint = requireText(sandboxProfileFingerprint, "sandboxProfileFingerprint");
        Objects.requireNonNull(acceptedAt, "acceptedAt 不能为空");
    }

    /** 校验文本参数。 */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
