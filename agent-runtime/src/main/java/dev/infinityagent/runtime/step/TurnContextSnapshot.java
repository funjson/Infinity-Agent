package dev.infinityagent.runtime.step;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.workspace.WorkspaceRef;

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
        WorkspaceRef workspaceRef,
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
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(modelRef, "modelRef 不能为空");
        Objects.requireNonNull(workspaceRef, "workspaceRef 不能为空");
        configurationFingerprint = requireText(configurationFingerprint, "configurationFingerprint");
        initialWorkspaceRevision = requireText(initialWorkspaceRevision, "initialWorkspaceRevision");
        Objects.requireNonNull(originalUserInput, "originalUserInput 不能为空");
        if (maxSteps < 1 || maxOutputTokens < 1) {
            throw new IllegalArgumentException("Turn 限制必须为正数");
        }
    }
    /**
     * 从持久化任务和轮次构建任务级不可变上下文快照。
     */
    public static TurnContextSnapshot from(
            AgentTask task,
            AgentTurn turn,
            AgentThread thread
    ) {
        Objects.requireNonNull(task, "task 不能为空");
        Objects.requireNonNull(turn, "turn 不能为空");
        Objects.requireNonNull(thread, "thread 不能为空");
        if (!task.threadId().equals(thread.id()) || !turn.threadId().equals(thread.id())) {
            throw new IllegalArgumentException("任务、轮次和会话的关联关系不一致");
        }
        return new TurnContextSnapshot(
                task.threadId(),
                task.turnId(),
                task.id(),
                task.modelRef(),
                thread.workspaceRef(),
                task.maxSteps(),
                task.maxOutputTokens(),
                task.parallelToolCalls(),
                task.configurationFingerprint(),
                task.initialWorkspaceRevision(),
                turn.userInput()
        );
    }

    /**
     * 使用默认工作区构建兼容旧测试的轮次快照。
     *
     * @param task 持久化任务
     * @param turn 持久化轮次
     * @return 使用默认工作区的轮次快照
     */
    public static TurnContextSnapshot from(AgentTask task, AgentTurn turn) {
        AgentThread syntheticThread = AgentThread.create(
                task.threadId(),
                task.modelRef(),
                WorkspaceRef.defaultRef(),
                turn.createdAt()
        );
        return from(task, turn, syntheticThread);
    }

    /**
     * 校验文本参数非空且去除首尾空白，校验失败时使用字段名称构造稳定异常。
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
