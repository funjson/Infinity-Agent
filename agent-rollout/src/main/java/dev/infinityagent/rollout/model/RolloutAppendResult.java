package dev.infinityagent.rollout.model;

import java.util.List;
import java.util.Objects;

/**
 * 描述持久化层成功分配 sequence 后的追加结果。
 *
 * @param previousHeadSequence 提交前 head
 * @param newHeadSequence 提交后 head
 * @param records 已持久化的连续记录
 */
public record RolloutAppendResult(
        long previousHeadSequence,
        long newHeadSequence,
        List<RolloutRecord> records
) {

    /** 校验结果记录必须严格覆盖 previous head 到 new head。 */
    public RolloutAppendResult {
        records = List.copyOf(Objects.requireNonNull(records, "records 不能为空"));
        if (previousHeadSequence < 0 || newHeadSequence <= previousHeadSequence) {
            throw new IllegalArgumentException("Rollout head 范围非法");
        }
        if (newHeadSequence - previousHeadSequence != records.size()) {
            throw new IllegalArgumentException("记录数量与 Rollout head 范围不一致");
        }
        long expected = previousHeadSequence + 1;
        for (RolloutRecord record : records) {
            if (record.threadSequence() != expected++) {
                throw new IllegalArgumentException("追加结果的 Thread sequence 不连续");
            }
        }
    }
}
