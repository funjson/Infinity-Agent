package dev.infinityagent.rollout.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 描述尚未由持久化层分配 Thread sequence 的 Rollout 记录。
 *
 * @param eventId 幂等事件标识
 * @param turnId 可选 Turn 标识
 * @param taskId 可选 Task 标识
 * @param stepId 可选 Step 标识
 * @param toolExecutionId 可选工具执行标识
 * @param originTaskAttempt 原始 Task attempt
 * @param recordType 记录类型
 * @param schemaVersion envelope 版本
 * @param payload 稳定载荷
 * @param createdAt 事实发生时间
 */
public record RolloutRecordDraft(
        UUID eventId,
        UUID turnId,
        UUID taskId,
        UUID stepId,
        UUID toolExecutionId,
        int originTaskAttempt,
        RolloutRecordType recordType,
        int schemaVersion,
        RolloutPayload payload,
        Instant createdAt
) {

    /** 校验记录草稿与最终记录使用相同的关联和载荷不变量。 */
    public RolloutRecordDraft {
        Objects.requireNonNull(eventId, "eventId 不能为空");
        Objects.requireNonNull(recordType, "recordType 不能为空");
        Objects.requireNonNull(payload, "payload 不能为空");
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
        RolloutRecord.validateCorrelation(taskId, stepId, toolExecutionId, originTaskAttempt);
        RolloutRecord.validatePayload(recordType, payload);
        if (schemaVersion <= 0) {
            throw new IllegalArgumentException("schemaVersion 必须大于零");
        }
    }

    /** 使用持久化层分配的 Thread sequence 形成不可变记录。 */
    public RolloutRecord assignSequence(UUID threadId, long threadSequence) {
        return new RolloutRecord(
                threadSequence,
                eventId,
                threadId,
                turnId,
                taskId,
                stepId,
                toolExecutionId,
                originTaskAttempt,
                recordType,
                schemaVersion,
                payload,
                createdAt
        );
    }
}
