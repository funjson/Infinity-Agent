package dev.infinityagent.tool.execution;

import dev.infinityagent.domain.cancellation.CancellationSignal;

import java.util.Objects;
import java.util.UUID;

/**
 * 封装工具执行所需的任务、步骤、世界状态和取消上下文。
 */
public record ToolContext(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        UUID stepId,
        String snapshotFingerprint,
        String workspaceRevision,
        int executionAttempt,
        CancellationSignal cancellationSignal
) {
    /**
     * 校验工具执行关联标识、步骤快照、工作区版本、执行次数和取消信号。
     */
    public ToolContext {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(stepId, "stepId must not be null");
        snapshotFingerprint = requireText(snapshotFingerprint, "snapshotFingerprint");
        workspaceRevision = requireText(workspaceRevision, "workspaceRevision");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal must not be null");
        if (executionAttempt < 1) {
            throw new IllegalArgumentException("executionAttempt must be positive");
        }
    }

        /**
     * 创建用于直接单元测试的最小工具上下文，并生成临时任务和步骤标识。
     */
    public ToolContext(UUID threadId, UUID turnId) {
        this(
                threadId,
                turnId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "direct-test",
                "unknown",
                1,
                CancellationSignal.NONE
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
