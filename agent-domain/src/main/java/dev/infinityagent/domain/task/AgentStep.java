package dev.infinityagent.domain.task;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示一次模型采样及其后续工具批次所组成的持久化执行步骤。
 */
public record AgentStep(
        UUID id,
        UUID taskId,
        int sequence,
        int taskAttempt,
        StepStatus status,
        String snapshotFingerprint,
        String toolCatalogHash,
        String worldStateHash,
        String workspaceRevision,
        Instant createdAt,
        Instant updatedAt
) {
    /**
     * 校验步骤序号、任务尝试次数、快照指纹、工作区版本和生命周期状态。
     */
    public AgentStep {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        snapshotFingerprint = requireText(snapshotFingerprint, "snapshotFingerprint");
        toolCatalogHash = requireText(toolCatalogHash, "toolCatalogHash");
        worldStateHash = requireText(worldStateHash, "worldStateHash");
        workspaceRevision = requireText(workspaceRevision, "workspaceRevision");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (sequence < 1 || taskAttempt < 1) {
            throw new IllegalArgumentException("sequence and taskAttempt must be positive");
        }
    }
    /**
     * 基于当前不可变对象创建状态更新后的副本。
     */
    public AgentStep withStatus(StepStatus newStatus, Instant now) {
        return new AgentStep(
                id,
                taskId,
                sequence,
                taskAttempt,
                newStatus,
                snapshotFingerprint,
                toolCatalogHash,
                worldStateHash,
                workspaceRevision,
                createdAt,
                now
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
