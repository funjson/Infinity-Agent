package dev.infinityagent.runtime.scheduler;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.api.RunTurnResult;

import java.util.List;
import java.util.Objects;

/**
 * 在调度器已经释放本地任务所有权后观察成功完成的 Task。
 *
 * <p>该扩展点对应 Codex Thread Idle 生命周期通知。监听器不能修改刚完成 Task 的
 * 终态；Goal 自动续跑等后续工作必须重新经过正常的 Turn START 与调度边界。</p>
 */
@FunctionalInterface
public interface TaskCompletionListener {
    /** 记录旁路扩展失败，不包含任务正文。 */
    InfinityLogger LOGGER = InfinityLogger.getLogger(TaskCompletionListener.class);

    /**
     * 处理已经完成并释放调度资源的任务。
     *
     * @param task 完成任务的稳定快照
     * @param result Harness 持久化后的完成结果
     */
    void onTaskCompleted(AgentTask task, RunTurnResult result);

    /**
     * 返回未注册生命周期扩展时使用的空监听器。
     *
     * @return 不产生后续任务的监听器
     */
    static TaskCompletionListener noop() {
        return (task, result) -> {
            // 保持基础调度器不依赖可选扩展。
        };
    }

    /**
     * 按注册顺序组合多个完成监听器。
     *
     * <p>每个监听器都是 Task 终态后的旁路扩展，不能改变 Harness 已提交的事实。一个
     * 监听器失败不会阻止其后监听器观察完成事件，具体失败必须由监听器自行安全记录。</p>
     *
     * @param listeners 待组合监听器
     * @return 顺序广播监听器
     */
    static TaskCompletionListener compose(List<TaskCompletionListener> listeners) {
        List<TaskCompletionListener> immutable = List.copyOf(
                Objects.requireNonNull(listeners, "listeners 不能为空")
        );
        return (task, result) -> {
            for (TaskCompletionListener listener : immutable) {
                try {
                    listener.onTaskCompleted(task, result);
                } catch (RuntimeException failure) {
                    // Task 终态已经提交。旁路扩展失败只能记录并等待自身恢复，不能阻止
                    // Goal、Memory 等其他监听器，也不能反转调用方收到的完成结果。
                    LOGGER.warn(
                            "infinity.agent.task.completion_listener_failed",
                            AgentLogContext.task(
                                    task.threadId(),
                                    task.turnId(),
                                    task.id()
                            ),
                            "listener=" + listener.getClass().getSimpleName()
                                    + " errorType=" + failure.getClass().getSimpleName()
                    );
                }
            }
        };
    }
}
