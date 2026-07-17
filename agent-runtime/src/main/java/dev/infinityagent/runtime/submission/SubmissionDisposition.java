package dev.infinityagent.runtime.submission;

/**
 * 描述一次用户输入是启动新任务还是注入当前任务。
 */
public enum SubmissionDisposition {
    /** 已创建新的 Turn 和持久化任务。 */
    STARTED,
    /** 输入已持久化，等待活动 Turn 的下一个安全采样边界。 */
    STEERED
}
