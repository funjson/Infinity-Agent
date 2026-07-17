package dev.infinityagent.runtime.api;

import java.util.Objects;
import java.util.UUID;

/**
 * 封装用户提交给 Agent Runtime 的一次轮次命令。
 */
public record RunTurnCommand(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        String userMessage
) {
    /**
     * 校验提交命令的会话、可选轮次与任务标识以及用户消息。
     */
    public RunTurnCommand {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(userMessage, "userMessage must not be null");
        userMessage = userMessage.trim();
        if (userMessage.isEmpty()) {
            throw new IllegalArgumentException("userMessage must not be blank");
        }
    }
    /**
     * 创建只指定 Thread 和用户消息的提交命令，由 Runtime 分配 Turn 与 Task 标识。
     */
    public RunTurnCommand(UUID threadId, String userMessage) {
        this(threadId, UUID.randomUUID(), UUID.randomUUID(), userMessage);
    }
}
