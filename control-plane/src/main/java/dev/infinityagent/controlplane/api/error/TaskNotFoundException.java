package dev.infinityagent.controlplane.api.error;

import java.util.UUID;

/**
 * 表示请求引用的 Agent Task 不存在。
 */
public final class TaskNotFoundException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /**
     * 创建包含缺失 Task 标识的业务异常。
     */
    public TaskNotFoundException(UUID taskId) {
        super("Task not found: " + taskId);
    }
}
