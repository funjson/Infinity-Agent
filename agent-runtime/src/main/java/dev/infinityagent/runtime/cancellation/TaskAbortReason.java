package dev.infinityagent.runtime.cancellation;

/**
 * 定义任务被中断或强制终止的稳定原因。
 */
public enum TaskAbortReason {
    /** 用户主动请求中断。 */ USER_INTERRUPTED,
    /** 新任务替换了当前活动任务。 */ REPLACED,
    /** Runtime 正在关闭。 */ SHUTDOWN,
    /** 调度器失去任务执行租约。 */ LEASE_LOST,
    /** 恢复流程决定终止旧任务。 */ RECOVERY_ABORT,
    /** 进程重启时任务已经处于中断中。 */ RESTART_DURING_INTERRUPTION,
    /** 其他控制面实例写入了中断状态。 */ REMOTE_INTERRUPTED
}
