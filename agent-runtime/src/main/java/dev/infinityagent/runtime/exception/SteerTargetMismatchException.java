package dev.infinityagent.runtime.exception;

import java.util.UUID;

/**
 * 表示 Steer 预期 Turn 与当前活动 Turn 不一致或已不存在。
 */
public final class SteerTargetMismatchException extends RuntimeException {
    private final UUID threadId;
    private final UUID expectedTurnId;
    private final UUID actualTurnId;

    /**
     * 创建 fail-closed 的 Steer 目标异常。
     *
     * @param threadId Thread 标识
     * @param expectedTurnId 调用方预期 Turn
     * @param actualTurnId 当前活动 Turn；不存在时为 {@code null}
     */
    public SteerTargetMismatchException(
            UUID threadId,
            UUID expectedTurnId,
            UUID actualTurnId
    ) {
        super("Steer target does not match the active turn");
        this.threadId = threadId;
        this.expectedTurnId = expectedTurnId;
        this.actualTurnId = actualTurnId;
    }

    /** 返回目标 Thread。 */
    public UUID threadId() {
        return threadId;
    }

    /** 返回调用方预期 Turn。 */
    public UUID expectedTurnId() {
        return expectedTurnId;
    }

    /** 返回实际活动 Turn；不存在时为 {@code null}。 */
    public UUID actualTurnId() {
        return actualTurnId;
    }
}
