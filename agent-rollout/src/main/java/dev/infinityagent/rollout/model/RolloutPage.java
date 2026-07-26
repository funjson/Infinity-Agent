package dev.infinityagent.rollout.model;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示按 Thread sequence 分页读取的 Rollout 记录。
 *
 * @param threadId Thread 标识
 * @param afterExclusive 请求游标
 * @param headSequence 读取事务观察到的 Thread head
 * @param records 当前页记录
 */
public record RolloutPage(
        UUID threadId,
        long afterExclusive,
        long headSequence,
        List<RolloutRecord> records
) {

    /** 校验分页记录属于同一 Thread 且从游标后一位开始连续排列。 */
    public RolloutPage {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        records = List.copyOf(Objects.requireNonNull(records, "records 不能为空"));
        if (afterExclusive < 0 || headSequence < afterExclusive) {
            throw new IllegalArgumentException("Rollout 分页游标非法");
        }
        long expected = afterExclusive + 1;
        for (RolloutRecord record : records) {
            if (!threadId.equals(record.threadId()) || record.threadSequence() != expected++) {
                throw new IllegalArgumentException("Rollout 分页包含跨 Thread 或不连续记录");
            }
        }
    }

    /** 返回当前页最后一条记录的 sequence；空页保持原游标。 */
    public long nextCursor() {
        return records.isEmpty() ? afterExclusive : records.getLast().threadSequence();
    }

    /** 判断读取事务观察到的 head 之后是否仍有记录。 */
    public boolean hasMore() {
        return nextCursor() < headSequence;
    }
}
