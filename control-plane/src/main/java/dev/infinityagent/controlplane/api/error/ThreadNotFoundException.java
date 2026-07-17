package dev.infinityagent.controlplane.api.error;

import java.util.UUID;

/**
 * 表示请求引用的 Agent Thread 不存在。
 */
public final class ThreadNotFoundException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /**
     * 创建包含缺失 Thread 标识的业务异常。
     */
    public ThreadNotFoundException(UUID threadId) {
        super("Thread not found: " + threadId);
    }
}
