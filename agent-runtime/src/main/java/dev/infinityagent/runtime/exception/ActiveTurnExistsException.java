package dev.infinityagent.runtime.exception;

import java.util.UUID;

/**
 * 表示调用方尝试启动新 Turn 时 Thread 仍存在活动 Turn。
 */
public final class ActiveTurnExistsException extends RuntimeException {
    private final UUID threadId;
    private final UUID activeTurnId;

    /**
     * 创建包含稳定 Thread 与活动 Turn 标识的冲突异常。
     *
     * @param threadId Thread 标识
     * @param activeTurnId 当前活动 Turn 标识
     */
    public ActiveTurnExistsException(UUID threadId, UUID activeTurnId) {
        super("Thread already has an active turn");
        this.threadId = threadId;
        this.activeTurnId = activeTurnId;
    }

    /** 返回发生冲突的 Thread 标识。 */
    public UUID threadId() {
        return threadId;
    }

    /** 返回当前活动 Turn 标识。 */
    public UUID activeTurnId() {
        return activeTurnId;
    }
}
