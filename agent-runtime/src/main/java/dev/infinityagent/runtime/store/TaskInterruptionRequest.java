package dev.infinityagent.runtime.store;

import dev.infinityagent.domain.transcript.AgentItemType;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 描述任务进入 {@code INTERRUPTING} 与追加取消审计事实的原子命令。
 *
 * <p>调用方只提供其持有的 task attempt 和已经脱敏的生命周期 Item。存储实现必须保证：
 * 状态迁移与 Item 要么同时提交，要么都不提交；相同 attempt 的重复请求保持幂等。</p>
 *
 * @param taskId 待中断任务标识
 * @param expectedTaskAttempt 调用方持有的 task attempt fencing token
 * @param cancellationRequestedItem 与中断状态同时追加的取消请求 Item
 */
public record TaskInterruptionRequest(
        UUID taskId,
        int expectedTaskAttempt,
        ItemWrite cancellationRequestedItem
) {
    /**
     * 校验任务标识、attempt 与取消请求事件类型。
     */
    public TaskInterruptionRequest {
        Objects.requireNonNull(taskId, "任务标识不能为空");
        Objects.requireNonNull(cancellationRequestedItem, "取消请求事件不能为空");
        if (expectedTaskAttempt < 1) {
            throw new IllegalArgumentException("任务尝试次数必须为正数");
        }
        if (cancellationRequestedItem.type() != AgentItemType.TASK_CANCELLATION_REQUESTED) {
            throw new IllegalArgumentException("中断命令只能携带 TASK_CANCELLATION_REQUESTED 事件");
        }
    }

    /**
     * 返回状态迁移与审计事件共同使用的请求时间。
     *
     * @return 取消请求 Item 的创建时间
     */
    public Instant requestedAt() {
        return cancellationRequestedItem.createdAt();
    }
}
