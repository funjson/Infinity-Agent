package dev.infinityagent.appserver.protocol;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示只用于实时展示、不能作为恢复事实的模型增量。
 *
 * @param threadId Thread 标识
 * @param turnId Turn 标识
 * @param taskId Task 标识
 * @param stepId Step 标识
 * @param modelAttempt 模型传输尝试
 * @param sequence 尝试内事件序号
 * @param outputIndex 供应商响应中的输出分区序号
 * @param contentIndex 输出分区中的内容序号
 * @param delta 文本或工具参数增量
 */
public record ModelDeltaView(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        UUID stepId,
        int modelAttempt,
        long sequence,
        long outputIndex,
        long contentIndex,
        String delta
) {
    /** 校验增量关联；正文仅在内存和连接中短暂存在。 */
    public ModelDeltaView {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(stepId, "stepId 不能为空");
        Objects.requireNonNull(delta, "delta 不能为空");
        if (modelAttempt < 1 || sequence < 0 || outputIndex < 0 || contentIndex < 0) {
            throw new IllegalArgumentException("模型尝试、事件序号或文本分区不合法");
        }
    }
}
