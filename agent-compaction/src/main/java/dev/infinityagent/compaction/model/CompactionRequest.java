package dev.infinityagent.compaction.model;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.model.info.ModelInfo;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 保存一次压缩模型调用的固定输入。
 *
 * @param compactionId 压缩事实标识
 * @param threadId Thread 标识
 * @param turnId 当前 Turn 标识
 * @param taskId 当前 Task 标识
 * @param taskAttempt Task fencing token
 * @param modelRef Turn 冻结的模型引用
 * @param modelInfo Turn 冻结的模型能力
 * @param entries 待压缩的完整历史前缀
 * @param compactedThroughSequence 前缀最后序号
 * @param requestedAt 请求时间
 */
public record CompactionRequest(
        UUID compactionId,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        int taskAttempt,
        ModelRef modelRef,
        ModelInfo modelInfo,
        List<TranscriptEntry> entries,
        long compactedThroughSequence,
        Instant requestedAt
) {
    /** 校验关联标识、fence、模型快照和连续前缀。 */
    public CompactionRequest {
        Objects.requireNonNull(compactionId, "compactionId 不能为空");
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(modelRef, "modelRef 不能为空");
        Objects.requireNonNull(modelInfo, "modelInfo 不能为空");
        Objects.requireNonNull(requestedAt, "requestedAt 不能为空");
        entries = List.copyOf(Objects.requireNonNull(entries, "entries 不能为空"));
        if (taskAttempt < 1 || compactedThroughSequence < 1 || entries.isEmpty()) {
            throw new IllegalArgumentException("压缩请求必须包含正数 fence 和非空历史前缀");
        }
        if (!modelRef.equals(modelInfo.modelRef())) {
            throw new IllegalArgumentException("压缩模型信息与模型引用不一致");
        }
        if (entries.getLast().sequence() != compactedThroughSequence) {
            throw new IllegalArgumentException("压缩截止序号必须等于历史前缀末尾序号");
        }
    }
}
