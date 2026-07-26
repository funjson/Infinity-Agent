package dev.infinityagent.runtime.step;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.domain.turn.TurnInputKind;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.task.TaskKind;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.model.info.ModelInfo;

import java.util.Objects;
import java.util.UUID;

/**
 * 保存任务级模型配置、并行策略和资源预算快照。
 */
public record TurnContextSnapshot(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        TaskKind taskKind,
        int taskAttempt,
        ModelRef modelRef,
        ModelInfo modelInfo,
        WorkspaceRef workspaceRef,
        int maxSteps,
        int maxOutputTokens,
        boolean parallelToolCalls,
        String configurationFingerprint,
        TurnInputKind initialInputKind,
        String originalUserInput
) {
    /**
     * 校验任务级模型配置、预算、逻辑工作区和原始用户输入。
     *
     * <p>该快照不保存工作区内容修订；实际修订由每个模型采样 Step 的
     * {@link WorldStateSnapshot} 固定，避免 Task 创建阶段产生未被模型使用的预捕获状态。</p>
     */
    public TurnContextSnapshot {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(taskKind, "taskKind 不能为空");
        if (taskAttempt < 1) {
            throw new IllegalArgumentException("taskAttempt 必须为正数");
        }
        Objects.requireNonNull(modelRef, "modelRef 不能为空");
        Objects.requireNonNull(modelInfo, "modelInfo 不能为空");
        if (!modelRef.equals(modelInfo.modelRef())) {
            throw new IllegalArgumentException("modelInfo 与 modelRef 必须指向同一模型");
        }
        Objects.requireNonNull(workspaceRef, "workspaceRef 不能为空");
        configurationFingerprint = requireText(configurationFingerprint, "configurationFingerprint");
        Objects.requireNonNull(initialInputKind, "initialInputKind 不能为空");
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
            AgentThread thread,
            ModelInfo modelInfo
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
                task.kind(),
                task.attempt(),
                task.modelRef(),
                modelInfo,
                thread.workspaceRef(),
                task.maxSteps(),
                task.maxOutputTokens(),
                task.parallelToolCalls(),
                task.configurationFingerprint(),
                turn.inputKind(),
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
    public static TurnContextSnapshot from(AgentTask task, AgentTurn turn, ModelInfo modelInfo) {
        AgentThread syntheticThread = AgentThread.create(
                task.threadId(),
                task.modelRef(),
                WorkspaceRef.defaultRef(),
                turn.createdAt()
        );
        return from(task, turn, syntheticThread, modelInfo);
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
