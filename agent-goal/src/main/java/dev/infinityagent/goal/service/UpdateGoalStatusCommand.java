package dev.infinityagent.goal.service;

import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.goal.model.GoalStatus;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示基于模型采样或控制面读取快照更新 Goal 状态的 CAS 命令。
 *
 * @param threadId 目标所属 Thread
 * @param expectedFence 调用方捕获的目标身份与 revision
 * @param newStatus 期望写入的状态
 */
public record UpdateGoalStatusCommand(
        UUID threadId,
        GoalRevisionFence expectedFence,
        GoalStatus newStatus
) {

    /**
     * 校验状态更新命令的关联标识和目标状态。
     */
    public UpdateGoalStatusCommand {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(expectedFence, "expectedFence must not be null");
        Objects.requireNonNull(newStatus, "newStatus must not be null");
    }
}
