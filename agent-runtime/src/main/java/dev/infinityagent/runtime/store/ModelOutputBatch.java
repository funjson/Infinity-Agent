package dev.infinityagent.runtime.store;

import dev.infinityagent.domain.task.StepStatus;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 描述一次模型响应在派发工具前必须完整提交的输出批次。
 *
 * <p>Transcript、观察 Item 与 Step 状态在同一事务提交。只有返回 {@code true} 后，
 * Runtime 才允许调用 ToolCallRuntime，避免恢复器看到半个工具调用清单。</p>
 */
public record ModelOutputBatch(
        UUID taskId,
        UUID stepId,
        int expectedTaskAttempt,
        StepStatus expectedStepStatus,
        StepStatus completedBatchStatus,
        List<TranscriptWrite> transcripts,
        List<ItemWrite> items,
        Instant completedAt
) {
    /** 校验模型输出批次及其目标 Step。 */
    public ModelOutputBatch {
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(stepId, "stepId must not be null");
        Objects.requireNonNull(expectedStepStatus, "expectedStepStatus must not be null");
        Objects.requireNonNull(completedBatchStatus, "completedBatchStatus must not be null");
        transcripts = List.copyOf(Objects.requireNonNull(transcripts, "transcripts must not be null"));
        items = List.copyOf(Objects.requireNonNull(items, "items must not be null"));
        Objects.requireNonNull(completedAt, "completedAt must not be null");
        if (expectedTaskAttempt < 1) {
            throw new IllegalArgumentException("expectedTaskAttempt must be positive");
        }
    }
}
