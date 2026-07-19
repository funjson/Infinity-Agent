package dev.infinityagent.runtime.store;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 描述最终模型响应从 {@code FINAL_READY} 检查点收口到 Turn 结果的原子命令。
 *
 * <p>该命令只承载成功响应路径。存储实现必须在同一事务中锁定 Task 与 Thread，校验
 * task attempt 和最终 Step，完成 Step 与任务进度，然后裁决晚到 Steer：没有待处理输入时
 * 同步完成 Task、Turn、Thread；存在待处理输入时保持聚合运行并返回
 * {@link TaskFinalizationOutcome#INPUT_PENDING}。</p>
 *
 * @param taskId 待收口任务标识
 * @param expectedTaskAttempt 调用方持有的 task attempt fencing token
 * @param finalStepId 已持久化为 {@code FINAL_READY} 的最终采样步骤标识
 * @param stepCompletedItem 与 Step 完成事实同事务追加的生命周期事件
 * @param turnCompletedItem 仅在无待处理输入时追加的 Turn 完成事件
 * @param finalizedAt 原子收口时间
 */
public record FinalResponseFinalization(
        UUID taskId,
        int expectedTaskAttempt,
        UUID finalStepId,
        ItemWrite stepCompletedItem,
        ItemWrite turnCompletedItem,
        Instant finalizedAt
) {
    /**
     * 校验最终响应收口命令的标识、fencing token 和生命周期事件。
     */
    public FinalResponseFinalization {
        Objects.requireNonNull(taskId, "任务标识不能为空");
        Objects.requireNonNull(finalStepId, "最终步骤标识不能为空");
        Objects.requireNonNull(stepCompletedItem, "步骤完成事件不能为空");
        Objects.requireNonNull(turnCompletedItem, "轮次完成事件不能为空");
        Objects.requireNonNull(finalizedAt, "收口时间不能为空");
        if (expectedTaskAttempt < 1) {
            throw new IllegalArgumentException("任务尝试次数必须为正数");
        }
    }
}
