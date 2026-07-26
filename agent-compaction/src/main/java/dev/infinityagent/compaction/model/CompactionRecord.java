package dev.infinityagent.compaction.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 保存一次已经原子安装的 Replacement History。
 *
 * @param compactionId 压缩标识
 * @param threadId Thread 标识
 * @param turnId 安装压缩的 Turn
 * @param taskId 安装压缩的 Task
 * @param taskAttempt 安装时的 Task attempt
 * @param compactedThroughSequence 被摘要替换的最后 Transcript 序号
 * @param visibleHead 安装前读取到的模型可见 head
 * @param summary Replacement History 摘要
 * @param mode 实际压缩模式
 * @param installedAt 安装时间
 */
public record CompactionRecord(
        UUID compactionId,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        int taskAttempt,
        long compactedThroughSequence,
        long visibleHead,
        String summary,
        CompactionMode mode,
        Instant installedAt
) {
    /** 校验持久化压缩事实完整。 */
    public CompactionRecord {
        Objects.requireNonNull(compactionId, "compactionId 不能为空");
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(summary, "summary 不能为空");
        Objects.requireNonNull(mode, "mode 不能为空");
        Objects.requireNonNull(installedAt, "installedAt 不能为空");
        if (taskAttempt < 1 || compactedThroughSequence < 1
                || visibleHead < compactedThroughSequence || summary.isBlank()) {
            throw new IllegalArgumentException("压缩记录的 fence、序号或摘要非法");
        }
    }
}
