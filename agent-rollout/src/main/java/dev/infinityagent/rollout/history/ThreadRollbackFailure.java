package dev.infinityagent.rollout.history;

/**
 * 定义 Thread 回滚的稳定失败分类。
 */
public enum ThreadRollbackFailure {
    /** Thread 不存在或没有 canonical Rollout。 */
    HISTORY_UNAVAILABLE,
    /** Thread 仍有活动 Turn，回滚必须等待其结束。 */
    ACTIVE_TURN,
    /** 调用方读取后的 Rollout head 已发生变化。 */
    STALE_HEAD
}
