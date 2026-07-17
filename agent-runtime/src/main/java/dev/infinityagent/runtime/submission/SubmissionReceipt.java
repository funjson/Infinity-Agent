package dev.infinityagent.runtime.submission;

import dev.infinityagent.runtime.scheduler.TaskHandle;
import java.util.Objects;
import java.util.UUID;

/**
 * 返回用户输入提交后的任务、轮次和处理方式。
 */
public record SubmissionReceipt(
        UUID submissionId,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        SubmissionDisposition disposition,
        TaskHandle taskHandle
) {
    /**
     * 校验一次提交回执中的会话、轮次、任务、处理方式和任务句柄。
     */
    public SubmissionReceipt {
        Objects.requireNonNull(submissionId, "submissionId must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(disposition, "disposition must not be null");
        Objects.requireNonNull(taskHandle, "taskHandle must not be null");
    }
}
