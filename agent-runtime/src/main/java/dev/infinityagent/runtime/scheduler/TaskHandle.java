package dev.infinityagent.runtime.scheduler;

import dev.infinityagent.runtime.api.RunTurnResult;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 表示本地或远端任务提交后的统一句柄。
 */
public final class TaskHandle {
    private final UUID taskId;
    private final CompletableFuture<RunTurnResult> localCompletion;

    /**
     * 校验任务标识和可选的本地完成信号。
     */
    private TaskHandle(UUID taskId, CompletableFuture<RunTurnResult> localCompletion) {
        this.taskId = Objects.requireNonNull(taskId, "taskId must not be null");
        this.localCompletion = localCompletion;
    }
    /**
     * 创建包含本地完成 Future 的任务句柄。
     */
    public static TaskHandle local(
            UUID taskId,
            CompletableFuture<RunTurnResult> completion
    ) {
        return new TaskHandle(
                taskId,
                Objects.requireNonNull(completion, "completion must not be null")
        );
    }
    /**
     * 创建只保存持久化任务标识的远端句柄。
     */
    public static TaskHandle detached(UUID taskId) {
        return new TaskHandle(taskId, null);
    }
    /**
     * 返回任务标识。
     */
    public UUID taskId() {
        return taskId;
    }
    /**
     * 判断任务句柄是否属于当前 Runtime 实例。
     */
    public boolean isLocal() {
        return localCompletion != null;
    }
    /**
     * 获取本地任务完成 Future。
     */
    public Optional<CompletableFuture<RunTurnResult>> localCompletion() {
        return Optional.ofNullable(localCompletion);
    }

        /**
     * 返回本地任务完成信号；远端分离句柄调用该方法时拒绝等待。
     */
    public CompletableFuture<RunTurnResult> completion() {
        if (localCompletion == null) {
            throw new IllegalStateException(
                    "Task is owned by another Infinity Agent runtime instance: " + taskId
            );
        }
        return localCompletion;
    }
}
