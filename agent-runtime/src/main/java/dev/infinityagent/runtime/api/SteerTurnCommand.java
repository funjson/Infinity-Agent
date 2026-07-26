package dev.infinityagent.runtime.api;

import dev.infinityagent.runtime.exception.UserInputRejectedException;
import dev.infinityagent.domain.turn.TurnInputKind;

import java.util.Objects;
import java.util.UUID;

/**
 * 描述向当前活动 Turn 显式追加用户输入的 Steer 命令。
 *
 * <p>Steer 必须携带调用方观察到的 {@code expectedTurnId}。随机生成的新 Turn 标识不能
 * 用于 Steer；Runtime 只在该标识与当前活动 Turn 完全一致时接纳输入，从而避免请求在
 * 并发终结后漂移到下一个 Turn。</p>
 *
 * @param threadId 目标 Thread
 * @param expectedTurnId 调用方预期仍处于活动状态的 Turn
 * @param messageId 客户端生成或 Runtime 分配的幂等消息标识
 * @param inputKind 输入信任来源
 * @param userMessage 待追加的用户输入
 */
public record SteerTurnCommand(
        UUID threadId,
        UUID expectedTurnId,
        UUID messageId,
        TurnInputKind inputKind,
        String userMessage
) {
    /**
     * 校验 Steer 目标与用户输入边界。
     */
    public SteerTurnCommand {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(expectedTurnId, "expectedTurnId must not be null");
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(inputKind, "inputKind must not be null");
        if (userMessage == null || userMessage.isBlank()) {
            throw UserInputRejectedException.blank(
                    RunTurnCommand.MAX_USER_INPUT_TEXT_CHARACTERS
            );
        }
        int actualCharacters = userMessage.codePointCount(0, userMessage.length());
        if (actualCharacters > RunTurnCommand.MAX_USER_INPUT_TEXT_CHARACTERS) {
            throw UserInputRejectedException.tooLarge(
                    actualCharacters,
                    RunTurnCommand.MAX_USER_INPUT_TEXT_CHARACTERS
            );
        }
    }

    /**
     * 创建由 Runtime 分配稳定消息标识的 Steer 命令。
     *
     * @param threadId 目标 Thread
     * @param expectedTurnId 预期活动 Turn
     * @param userMessage 用户输入
     */
    public SteerTurnCommand(UUID threadId, UUID expectedTurnId, String userMessage) {
        this(threadId, expectedTurnId, UUID.randomUUID(), TurnInputKind.USER, userMessage);
    }

    /**
     * 创建带调用方幂等消息标识的显式用户 Steer。
     *
     * @param threadId 目标 Thread
     * @param expectedTurnId 预期活动 Turn
     * @param messageId 调用方幂等消息标识
     * @param userMessage 用户输入
     */
    public SteerTurnCommand(
            UUID threadId,
            UUID expectedTurnId,
            UUID messageId,
            String userMessage
    ) {
        this(threadId, expectedTurnId, messageId, TurnInputKind.USER, userMessage);
    }

    /**
     * 创建由 Runtime 扩展注入活动 Turn 的内部上下文 Steer。
     *
     * @param threadId 目标 Thread
     * @param expectedTurnId 预期活动 Turn
     * @param contextFragment 带内部来源的 contextual user fragment
     * @return 不冒充用户输入的 Steer 命令
     */
    public static SteerTurnCommand internalContext(
            UUID threadId,
            UUID expectedTurnId,
            String contextFragment
    ) {
        return new SteerTurnCommand(
                threadId,
                expectedTurnId,
                UUID.randomUUID(),
                TurnInputKind.INTERNAL_CONTEXT,
                contextFragment
        );
    }
}
