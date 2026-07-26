package dev.infinityagent.runtime.scheduler;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.runtime.api.RunTurnResult;

/**
 * 在调度器已经释放本地任务所有权后观察成功完成的 Task。
 *
 * <p>该扩展点对应 Codex Thread Idle 生命周期通知。监听器不能修改刚完成 Task 的
 * 终态；Goal 自动续跑等后续工作必须重新经过正常的 Turn START 与调度边界。</p>
 */
@FunctionalInterface
public interface TaskCompletionListener {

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
}
