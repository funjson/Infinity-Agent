package dev.infinityagent.rollout.store;

import java.io.Serial;

/**
 * 表示追加批次观察到的 expected head 已被并发提交推进。
 */
public final class RolloutConcurrencyException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    /** 使用稳定错误信息创建并发冲突。 */
    public RolloutConcurrencyException(String message) {
        super(message);
    }
}
