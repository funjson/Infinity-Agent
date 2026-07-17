package dev.infinityagent.runtime.step;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.domain.model.ModelRef;

import java.util.Objects;
import java.util.UUID;

/**
 * 保存任务级模型配置、并行策略和资源预算快照。
 */
public record TurnContextSnapshot(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        ModelRef modelRef,
        int maxSteps,
        int maxOutputTokens,
        boolean parallelToolCalls,
        String configurationFingerprint,
        String initialWorkspaceRevision,
        String originalUserInput
) {
    /**
     * 校验任务级模型配置、预算、工作区基线和原始用户输入。
     */
    public TurnContextSnapshot {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(modelRef, "modelRef must not be null");
        configurationFingerprint = requireText(configurationFingerprint, "configurationFingerprint");
        initialWorkspaceRevision = requireText(initialWorkspaceRevision, "initialWorkspaceRevision");
        Objects.requireNonNull(originalUserInput, "originalUserInput must not be null");
        if (maxSteps < 1 || maxOutputTokens < 1) {
            throw new IllegalArgumentException("turn limits must be positive");
        }
    }
    /**
     * 从持久化任务和轮次构建任务级不可变上下文快照。
     */
    public static TurnContextSnapshot from(AgentTask task, AgentTurn turn) {
        return new TurnContextSnapshot(
                task.threadId(),
                task.turnId(),
                task.id(),
                task.modelRef(),
                task.maxSteps(),
                task.maxOutputTokens(),
                task.parallelToolCalls(),
                task.configurationFingerprint(),
                task.initialWorkspaceRevision(),
                turn.userInput()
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
