package dev.infinityagent.rollout.history;

import java.io.Serial;
import java.util.Objects;

/**
 * 表示 Thread 回滚在稳定前置条件上失败。
 */
public final class ThreadRollbackException extends RuntimeException {
    /** 固定异常序列化版本，避免 JVM 默认值随类结构变化。 */
    @Serial
    private static final long serialVersionUID = 1L;

    private final ThreadRollbackFailure failure;

    /** 创建不携带用户正文的稳定回滚异常。 */
    public ThreadRollbackException(ThreadRollbackFailure failure, String message) {
        super(message);
        this.failure = Objects.requireNonNull(failure, "failure 不能为空");
    }

    /** 返回可映射为 API 错误码的失败分类。 */
    public ThreadRollbackFailure failure() {
        return failure;
    }
}
