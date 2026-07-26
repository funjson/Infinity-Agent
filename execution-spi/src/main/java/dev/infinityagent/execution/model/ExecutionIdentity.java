package dev.infinityagent.execution.model;

import java.util.Objects;
import java.util.UUID;

/**
 * 保存执行请求的稳定幂等标识和 Agent 关联标识。
 *
 * <p>executionId 必须由控制面预先生成并持久化。Worker 收到同一 executionId
 * 时只能返回原执行，不能再次产生副作用。</p>
 */
public record ExecutionIdentity(
        String executionId,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        UUID stepId,
        String toolCallId,
        int taskAttempt
) {
    /**
     * 校验稳定标识、Agent 关联关系和任务尝试次数。
     */
    public ExecutionIdentity {
        executionId = requireText(executionId, "executionId");
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(stepId, "stepId 不能为空");
        toolCallId = requireText(toolCallId, "toolCallId");
        if (taskAttempt < 1) {
            throw new IllegalArgumentException("taskAttempt 必须大于零");
        }
    }

    /**
     * 校验文本值非空并去除首尾空白。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
