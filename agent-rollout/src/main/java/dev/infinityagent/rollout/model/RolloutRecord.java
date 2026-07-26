package dev.infinityagent.rollout.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示一个 Thread canonical Rollout 中不可变的追加记录。
 *
 * @param threadSequence Thread 内严格连续的序号
 * @param eventId 跨重试保持稳定的幂等事件标识
 * @param threadId Thread 标识
 * @param turnId 可选 Turn 标识
 * @param taskId 可选 Task 标识
 * @param stepId 可选 Step 标识
 * @param toolExecutionId 可选工具执行标识
 * @param originTaskAttempt 事实最初产生时的 Task attempt；会话级事实为零
 * @param recordType 记录类型
 * @param schemaVersion Rollout envelope 结构版本
 * @param payload 稳定载荷
 * @param createdAt 事实发生时间
 */
public record RolloutRecord(
        long threadSequence,
        UUID eventId,
        UUID threadId,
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

    /** 校验严格正序号、关联标识、attempt 和载荷类型。 */
    public RolloutRecord {
        if (threadSequence <= 0) {
            throw new IllegalArgumentException("threadSequence 必须大于零");
        }
        Objects.requireNonNull(eventId, "eventId 不能为空");
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(recordType, "recordType 不能为空");
        Objects.requireNonNull(payload, "payload 不能为空");
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
        validateCorrelation(taskId, stepId, toolExecutionId, originTaskAttempt);
        validatePayload(recordType, payload);
        if (schemaVersion <= 0) {
            throw new IllegalArgumentException("schemaVersion 必须大于零");
        }
    }

    /** 返回用于 Replay 检查点哈希的稳定表示。 */
    public String canonicalForm() {
        return threadSequence + "\n" + eventId + "\n" + threadId + "\n"
                + nullable(turnId) + "\n" + nullable(taskId) + "\n" + nullable(stepId) + "\n"
                + nullable(toolExecutionId) + "\n" + originTaskAttempt + "\n"
                + recordType + "\n" + schemaVersion + "\n" + createdAt + "\n"
                + payload.canonicalForm();
    }

    /** 校验任务级关联字段不能形成半关联记录。 */
    static void validateCorrelation(
            UUID taskId,
            UUID stepId,
            UUID toolExecutionId,
            int originTaskAttempt
    ) {
        if (originTaskAttempt < 0) {
            throw new IllegalArgumentException("originTaskAttempt 不能为负数");
        }
        if (taskId == null && (stepId != null || toolExecutionId != null || originTaskAttempt != 0)) {
            throw new IllegalArgumentException("无 taskId 的记录不能携带 Step、Tool 或 Task attempt");
        }
        if (taskId != null && originTaskAttempt <= 0) {
            throw new IllegalArgumentException("任务级记录必须携带正数 originTaskAttempt");
        }
    }

    /** 校验回滚类型只能使用类型化回滚载荷。 */
    static void validatePayload(RolloutRecordType type, RolloutPayload payload) {
        boolean rollbackPayload = payload instanceof RollbackMarkerPayload;
        if (type == RolloutRecordType.ROLLBACK_MARKER && !rollbackPayload) {
            throw new IllegalArgumentException("ROLLBACK_MARKER 必须使用 RollbackMarkerPayload");
        }
        if (type != RolloutRecordType.ROLLBACK_MARKER && rollbackPayload) {
            throw new IllegalArgumentException("RollbackMarkerPayload 只能用于 ROLLBACK_MARKER");
        }
    }

    /** 把可空 UUID 转换为稳定的指纹文本。 */
    private static String nullable(UUID value) {
        return value == null ? "-" : value.toString();
    }
}
