package dev.infinityagent.policy.approval;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示 Runtime 在派发前持久化的一次待审批请求。
 *
 * <p>参数哈希、Workspace 版本和权限配置指纹共同约束审批适用范围。
 * 任一事实变化后都必须创建新请求，不能复用旧决定。</p>
 */
public record ApprovalRequest(
        UUID id,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        int taskAttempt,
        UUID stepId,
        String callId,
        String toolName,
        String argumentsHash,
        String workspaceRevision,
        String permissionProfileFingerprint,
        ApprovalRequirement requirement,
        Instant createdAt
) {
    /**
     * 校验审批请求的任务围栏、调用绑定和创建时间。
     */
    public ApprovalRequest {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(stepId, "stepId must not be null");
        callId = requireText(callId, "callId");
        toolName = requireText(toolName, "toolName");
        argumentsHash = requireText(argumentsHash, "argumentsHash");
        workspaceRevision = requireText(workspaceRevision, "workspaceRevision");
        permissionProfileFingerprint = requireText(
                permissionProfileFingerprint,
                "permissionProfileFingerprint"
        );
        Objects.requireNonNull(requirement, "requirement must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        if (taskAttempt < 1) {
            throw new IllegalArgumentException("taskAttempt must be positive");
        }
    }

    /**
     * 规范化非空文本字段。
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
