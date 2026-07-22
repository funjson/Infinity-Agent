package dev.infinityagent.model.stream;

import java.util.Objects;

/**
 * 表示模型最终可见文本的一段增量。
 *
 * @param context 模型流上下文
 * @param sequence 当前模型尝试内的事件序号
 * @param outputIndex 供应商流中的瞬时文本分区序号；Chat 固定为零，不能与合成完成项索引关联
 * @param contentIndex 输出项内部的内容分区序号；Chat Completions 固定为零
 * @param delta 文本增量
 */
public record ModelTextDelta(
        ModelStreamContext context,
        long sequence,
        long outputIndex,
        long contentIndex,
        String delta
) implements ModelStreamEvent {
    /**
     * 校验文本增量的关联信息和边界值。
     */
    public ModelTextDelta {
        Objects.requireNonNull(context, "context must not be null");
        if (sequence < 0 || outputIndex < 0 || contentIndex < 0) {
            throw new IllegalArgumentException(
                    "sequence, outputIndex and contentIndex must be non-negative"
            );
        }
        Objects.requireNonNull(delta, "delta must not be null");
        if (delta.isEmpty()) {
            throw new IllegalArgumentException("delta must not be empty");
        }
    }
}
