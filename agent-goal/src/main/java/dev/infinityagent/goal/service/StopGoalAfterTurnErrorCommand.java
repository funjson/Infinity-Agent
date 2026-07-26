package dev.infinityagent.goal.service;

import dev.infinityagent.goal.model.GoalStatus;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示终止性 Turn Error 对采样时活动 Goal 的停止命令。
 *
 * @param threadId 发生错误的 Thread
 * @param eventId 由 Turn 与错误原因生成的稳定幂等事件标识
 * @param expectedGoalId 该 Turn 实际采样时绑定的 Goal 标识
 * @param newStatus 只能是 BLOCKED 或 USAGE_LIMITED
 */
public record StopGoalAfterTurnErrorCommand(
        UUID threadId,
        UUID eventId,
        UUID expectedGoalId,
        GoalStatus newStatus
) {
    /** 校验标识与允许的系统终止状态。 */
    public StopGoalAfterTurnErrorCommand {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(expectedGoalId, "expectedGoalId must not be null");
        Objects.requireNonNull(newStatus, "newStatus must not be null");
        if (newStatus != GoalStatus.BLOCKED && newStatus != GoalStatus.USAGE_LIMITED) {
            throw new IllegalArgumentException("Turn Error 只能把 Goal 停止为 BLOCKED 或 USAGE_LIMITED");
        }
    }
}
