package dev.infinityagent.goal.service;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示一次模型或任务执行对 Goal 使用量的增量记账命令。
 *
 * @param eventId 跨事务重试保持稳定的使用量事实标识
 * @param threadId 目标所属 Thread
 * @param expectedGoalId 产生使用量时绑定的目标标识
 * @param tokenDelta 新增 Token 数
 * @param timeDeltaSeconds 新增运行秒数
 */
public record RecordGoalUsageCommand(
        UUID eventId,
        UUID threadId,
        UUID expectedGoalId,
        long tokenDelta,
        long timeDeltaSeconds
) {

    /**
     * 校验目标标识和非负使用量增量。
     */
    public RecordGoalUsageCommand {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(expectedGoalId, "expectedGoalId must not be null");
        if (tokenDelta < 0 || timeDeltaSeconds < 0) {
            throw new IllegalArgumentException("usage delta must not be negative");
        }
    }
}
