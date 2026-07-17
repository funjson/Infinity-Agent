package dev.infinityagent.runtime.scheduler;

import java.util.Objects;
import java.util.UUID;

/**
 * 描述当前 Runtime 实例持有的活动任务。
 */
public record ActiveTaskHandle(UUID taskId, UUID turnId, TaskHandle handle) {
    /**
     * 校验活动任务、轮次和本地或远端任务句柄之间的关联关系。
     */
    public ActiveTaskHandle {
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(handle, "handle must not be null");
    }
}
