package dev.infinityagent.runtime.harness;

import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.task.TaskKind;

/**
 * 定义在 Agent Harness 中运行的可扩展任务工作流。
 */
public interface SessionTask {
    /**
     * 返回 SessionTask 的稳定工作流类型。
     */
    TaskKind kind();

    /**
     * 执行任务工作流并返回 Harness 可处理的结果。
     */
    SessionTaskResult run(TaskExecutionContext context, CancellationSignal cancellationSignal);

    /**
     * 在任务中断后执行工作流专属清理；默认实现不需要额外动作。
     */
    default void abort(TaskExecutionContext context, TaskAbortReason reason) {
        // 大多数任务不需要额外清理；进程型工具由各自执行器负责终止子进程和释放资源。
    }
}
