package dev.infinityagent.runtime.store;

import dev.infinityagent.domain.task.AgentStep;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 表示一批按模型调用顺序形成的工具观察结果及其 Step 完成事实。
 *
 * <p>工具结果与 Step 完成必须在同一持久化事务中提交。若先逐条写入结果、再单独完成
 * Step，进程在两者之间崩溃后，恢复器会再次从工具账本重建结果并产生重复 Observation。
 * 该聚合命令把这一崩溃窗口收敛为单一提交边界。</p>
 *
 * @param completedStep 待完成的 Step 快照
 * @param expectedTaskAttempt 当前执行者持有的 Task fencing token
 * @param observations 按模型原始 Tool Call 顺序排列的工具结果
 * @param completedItem Step 完成事件
 * @param committedAt 聚合提交时间
 */
public record ToolObservationBatch(
        AgentStep completedStep,
        int expectedTaskAttempt,
        List<TranscriptWrite> observations,
        ItemWrite completedItem,
        Instant committedAt
) {
    /**
     * 校验批次必需字段，并冻结工具观察顺序。
     */
    public ToolObservationBatch {
        completedStep = Objects.requireNonNull(completedStep, "completedStep must not be null");
        if (expectedTaskAttempt < 1) {
            throw new IllegalArgumentException("expectedTaskAttempt must be positive");
        }
        observations = List.copyOf(Objects.requireNonNull(
                observations,
                "observations must not be null"
        ));
        completedItem = Objects.requireNonNull(completedItem, "completedItem must not be null");
        committedAt = Objects.requireNonNull(committedAt, "committedAt must not be null");
    }
}
