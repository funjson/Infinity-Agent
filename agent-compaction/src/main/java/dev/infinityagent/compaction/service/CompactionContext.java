package dev.infinityagent.compaction.service;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.model.info.ModelInfo;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 保存 Runtime 安全点交给压缩服务的固定任务上下文。
 */
public record CompactionContext(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        int taskAttempt,
        ModelRef modelRef,
        ModelInfo modelInfo,
        List<TranscriptEntry> visibleTranscript,
        Instant now
) {
    /** 校验安全点上下文。 */
    public CompactionContext {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(modelRef, "modelRef 不能为空");
        Objects.requireNonNull(modelInfo, "modelInfo 不能为空");
        Objects.requireNonNull(now, "now 不能为空");
        visibleTranscript = List.copyOf(Objects.requireNonNull(
                visibleTranscript,
                "visibleTranscript 不能为空"
        ));
        if (taskAttempt < 1) {
            throw new IllegalArgumentException("taskAttempt 必须为正数");
        }
    }
}
