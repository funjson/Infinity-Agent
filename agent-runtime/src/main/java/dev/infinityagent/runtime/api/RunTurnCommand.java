package dev.infinityagent.runtime.api;

import dev.infinityagent.runtime.exception.UserInputRejectedException;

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
     * Codex 协议公开的单次用户文本字符上限：{@code 1 << 20} 个 Unicode scalar value。
     * Java 使用 code point 计数与 Rust {@code chars().count()} 保持一致。
     */
    public static final int MAX_USER_INPUT_TEXT_CHARACTERS = 1 << 20;

    /**
     * 校验提交命令的会话、可选轮次与任务标识以及用户消息。
     */
    public RunTurnCommand {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        // HTTP、SDK 与内部调用都通过同一命令校验输入；null 和纯空白必须得到相同的
        // 稳定错误，不能让某一入口先抛出携带实现细节的 NullPointerException。
        if (userMessage == null || userMessage.isBlank()) {
            throw UserInputRejectedException.blank(MAX_USER_INPUT_TEXT_CHARACTERS);
        }
        int actualCharacters = userMessage.codePointCount(0, userMessage.length());
        if (actualCharacters > MAX_USER_INPUT_TEXT_CHARACTERS) {
            throw UserInputRejectedException.tooLarge(
                    actualCharacters,
                    MAX_USER_INPUT_TEXT_CHARACTERS
            );
        }
    }
    /**
     * 创建只指定 Thread 和用户消息的提交命令，由 Runtime 分配 Turn 与 Task 标识。
     */
    public RunTurnCommand(UUID threadId, String userMessage) {
        this(threadId, UUID.randomUUID(), UUID.randomUUID(), userMessage);
    }
}
