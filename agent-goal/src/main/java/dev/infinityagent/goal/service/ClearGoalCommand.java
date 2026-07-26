package dev.infinityagent.goal.service;

import dev.infinityagent.goal.model.GoalRevisionFence;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示控制面基于旧快照清除当前 Goal 的命令。
 *
 * @param threadId 目标所属 Thread
 * @param expectedFence 控制面读取的目标身份与 revision
 */
public record ClearGoalCommand(UUID threadId, GoalRevisionFence expectedFence) {

    /**
     * 校验清除命令必须携带 Thread 和 Goal 栅栏。
     */
    public ClearGoalCommand {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(expectedFence, "expectedFence must not be null");
    }
}
