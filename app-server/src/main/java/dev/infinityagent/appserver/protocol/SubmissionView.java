package dev.infinityagent.appserver.protocol;

import java.util.Objects;
import java.util.UUID;

/**
 * 描述 Turn START 或 STEER 已被 Runtime 接受后的关联标识。
 *
 * @param submissionId 提交标识
 * @param threadId Thread 标识
 * @param turnId Turn 标识
 * @param taskId Task 标识
 * @param disposition STARTED 或 STEERED
 */
public record SubmissionView(
        UUID submissionId,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        String disposition
) {
    /** 校验提交关联和处理方式。 */
    public SubmissionView {
        Objects.requireNonNull(submissionId, "submissionId 不能为空");
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(disposition, "disposition 不能为空");
    }
}
