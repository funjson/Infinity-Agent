package dev.infinityagent.rollout.model;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 描述一次需要与领域投影同事务提交的 Rollout 追加批次。
 *
 * @param threadId 目标 Thread
 * @param expectedHeadSequence 调用者观察到的当前 Thread head；空历史为零
 * @param records 按业务事实顺序排列的记录草稿
 */
public record RolloutAppendBatch(
        UUID threadId,
        long expectedHeadSequence,
        List<RolloutRecordDraft> records
) {

    /** 校验 head、非空批次和批次内幂等事件标识唯一。 */
    public RolloutAppendBatch {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        records = List.copyOf(Objects.requireNonNull(records, "records 不能为空"));
        if (expectedHeadSequence < 0) {
            throw new IllegalArgumentException("expectedHeadSequence 不能为负数");
        }
        if (records.isEmpty()) {
            throw new IllegalArgumentException("Rollout 追加批次不能为空");
        }
        Set<UUID> eventIds = new HashSet<>();
        for (RolloutRecordDraft record : records) {
            if (!eventIds.add(record.eventId())) {
                throw new IllegalArgumentException("同一批次不能包含重复 eventId");
            }
        }
    }
}
