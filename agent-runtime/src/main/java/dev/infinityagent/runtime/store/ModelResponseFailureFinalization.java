package dev.infinityagent.runtime.store;

import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.transcript.AgentItemType;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 描述非正常模型响应输出、FAILED Step 与失败任务聚合的单事务收口命令。
 *
 * <p>该命令只用于模型已经返回 {@code MAX_OUTPUT} 或 {@code FAILED} 的情况。调用方
 * 必须排除工具调用，只携带已完成文本和 Provider State；存储实现负责在同一原子边界
 * 内追加输出、关闭 Step，并终结 Task、Turn 与 Thread，从而消除进程崩溃后的自动重采样窗口。</p>
 *
 * @param taskId 待终结任务标识
 * @param expectedTaskAttempt 当前执行者持有的 fencing token
 * @param stepId 当前模型步骤标识
 * @param expectedStepStatus 预期步骤状态，通常为 MODEL_RUNNING
 * @param transcripts 已完成的模型可见输出
 * @param items 已完成的客户端观察事件
 * @param failureItem 稳定且不包含模型正文的错误事件
 * @param finalizedAt 统一收口时间
 */
public record ModelResponseFailureFinalization(
        UUID taskId,
        int expectedTaskAttempt,
        UUID stepId,
        StepStatus expectedStepStatus,
        List<TranscriptWrite> transcripts,
        List<ItemWrite> items,
        ItemWrite failureItem,
        Instant finalizedAt
) {
    /** 校验模型失败聚合命令的关联标识、输出集合与稳定错误事件。 */
    public ModelResponseFailureFinalization {
        Objects.requireNonNull(taskId, "任务标识不能为空");
        Objects.requireNonNull(stepId, "步骤标识不能为空");
        Objects.requireNonNull(expectedStepStatus, "预期步骤状态不能为空");
        transcripts = List.copyOf(Objects.requireNonNull(transcripts, "输出 Transcript 不能为空"));
        items = List.copyOf(Objects.requireNonNull(items, "输出事件不能为空"));
        Objects.requireNonNull(failureItem, "失败事件不能为空");
        Objects.requireNonNull(finalizedAt, "收口时间不能为空");
        if (expectedTaskAttempt < 1) {
            throw new IllegalArgumentException("任务尝试次数必须为正数");
        }
        if (failureItem.type() != AgentItemType.ERROR) {
            throw new IllegalArgumentException("模型响应失败收口必须携带 ERROR 事件");
        }
    }
}
