package dev.infinityagent.domain.turn;

import dev.infinityagent.domain.task.AgentTask;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示一次用户输入到 Agent 结束响应之间的持久化轮次。
 */
public record AgentTurn(
        UUID id,
        UUID threadId,
        long sequence,
        TurnStatus status,
        TurnInputKind inputKind,
        String userInput,
        Instant createdAt,
        Instant updatedAt
) {
    /**
     * 校验轮次标识、会话关联、用户输入、状态和时间字段。
     */
    public AgentTurn {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(inputKind, "inputKind must not be null");
        Objects.requireNonNull(userInput, "userInput must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (sequence < 1) {
            throw new IllegalArgumentException("sequence must be positive");
        }
    }
}
