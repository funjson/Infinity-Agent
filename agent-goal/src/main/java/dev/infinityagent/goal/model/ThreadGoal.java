package dev.infinityagent.goal.model;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 表示一个 Thread 当前唯一的长期目标及其累计使用量。
 *
 * <p>Goal 是跨 Turn 的控制面对象，不是一次 Turn 的完成契约。`goalId` 用于隔离目标替换，
 * `revision` 用于拒绝基于旧快照产生的状态写入。</p>
 *
 * @param goalId 当前目标的稳定标识
 * @param threadId 目标所属 Thread
 * @param revision 从一开始递增的乐观锁修订号
 * @param objective 用户明确要求追踪的目标正文
 * @param status 当前目标状态
 * @param tokenBudget 可选的 Token 硬预算
 * @param tokensUsed 已累计的 Token 使用量
 * @param timeUsedSeconds 已累计的运行时间秒数
 * @param createdAt 当前目标创建时间
 * @param updatedAt 当前目标最后更新时间
 */
public record ThreadGoal(
        UUID goalId,
        UUID threadId,
        long revision,
        String objective,
        GoalStatus status,
        Long tokenBudget,
        long tokensUsed,
        long timeUsedSeconds,
        Instant createdAt,
        Instant updatedAt
) {

    /**
     * 校验 Goal 身份、修订号、预算、使用量和时间顺序等领域不变量。
     */
    public ThreadGoal {
        Objects.requireNonNull(goalId, "goalId must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        objective = requireText(objective, "objective");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (revision < 1) {
            throw new IllegalArgumentException("revision must be positive");
        }
        if (tokenBudget != null && tokenBudget < 1) {
            throw new IllegalArgumentException("tokenBudget must be positive when present");
        }
        if (tokensUsed < 0 || timeUsedSeconds < 0) {
            throw new IllegalArgumentException("goal usage must not be negative");
        }
        if (updatedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("updatedAt must not be before createdAt");
        }
    }

    /**
     * 创建处于 {@link GoalStatus#ACTIVE} 状态的新目标。
     *
     * @param goalId 新目标标识
     * @param threadId 所属 Thread
     * @param objective 目标正文
     * @param tokenBudget 可选 Token 预算
     * @param now 创建时间
     * @return 修订号为一、使用量为零的新目标
     */
    public static ThreadGoal create(
            UUID goalId,
            UUID threadId,
            String objective,
            Long tokenBudget,
            Instant now
    ) {
        return new ThreadGoal(
                goalId,
                threadId,
                1,
                objective,
                GoalStatus.ACTIVE,
                tokenBudget,
                0,
                0,
                now,
                now
        );
    }

    /**
     * 基于当前修订创建状态更新后的不可变 Goal。
     *
     * @param newStatus 新状态
     * @param now 更新时间
     * @return 修订号递增一的新快照；状态未变化时返回当前对象
     */
    public ThreadGoal changeStatus(GoalStatus newStatus, Instant now) {
        Objects.requireNonNull(newStatus, "newStatus must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (status == newStatus) {
            return this;
        }
        return new ThreadGoal(
                goalId,
                threadId,
                revision + 1,
                objective,
                newStatus,
                tokenBudget,
                tokensUsed,
                timeUsedSeconds,
                createdAt,
                now
        );
    }

    /**
     * 应用控制面对已有 Goal 的部分更新，同时保留 Goal 身份、累计用量和创建时间。
     *
     * <p>省略字段保持当前值。一次有效控制面更新始终把 revision 推进一，即使调用方显式
     * 提交的值与当前值相同；这样 canonical Rollout 能保留已接受的外部控制事实，重试则由
     * Store 使用旧栅栏和稳定事件键幂等返回首次结果。</p>
     *
     * @param objectiveUpdate 可选的新目标正文
     * @param statusUpdate 可选的新状态
     * @param tokenBudgetUpdate 可选的新 Token 预算
     * @param now 更新发生时间
     * @return 保持 goalId 且 revision 递增一的新快照
     */
    public ThreadGoal updateFromControlPlane(
            Optional<String> objectiveUpdate,
            Optional<GoalStatus> statusUpdate,
            Optional<Long> tokenBudgetUpdate,
            Instant now
    ) {
        Objects.requireNonNull(objectiveUpdate, "objectiveUpdate must not be null");
        Objects.requireNonNull(statusUpdate, "statusUpdate must not be null");
        Objects.requireNonNull(tokenBudgetUpdate, "tokenBudgetUpdate must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (objectiveUpdate.isEmpty() && statusUpdate.isEmpty() && tokenBudgetUpdate.isEmpty()) {
            throw new IllegalArgumentException("goal update must contain at least one field");
        }

        String nextObjective = objectiveUpdate
                .map(value -> requireText(value, "objective"))
                .orElse(objective);
        GoalStatus nextStatus = statusUpdate.orElse(status);
        Long nextTokenBudget = tokenBudgetUpdate.orElse(tokenBudget);
        if (nextTokenBudget != null && nextTokenBudget < 1) {
            throw new IllegalArgumentException("tokenBudget must be positive when present");
        }
        return new ThreadGoal(
                goalId,
                threadId,
                revision + 1,
                nextObjective,
                nextStatus,
                nextTokenBudget,
                tokensUsed,
                timeUsedSeconds,
                createdAt,
                now
        );
    }

    /**
     * 原子累加模型 Token 与运行时间，并在活动目标达到预算时转为预算受限。
     *
     * <p>这里只在 ACTIVE 状态自动切换 BUDGET_LIMITED，避免记账操作覆盖用户暂停、阻塞或
     * 已完成状态。</p>
     *
     * @param tokenDelta 本次新增 Token 数
     * @param timeDeltaSeconds 本次新增运行秒数
     * @param now 更新时间
     * @return 使用量和修订号均已更新的新快照
     */
    public ThreadGoal addUsage(long tokenDelta, long timeDeltaSeconds, Instant now) {
        if (tokenDelta < 0 || timeDeltaSeconds < 0) {
            throw new IllegalArgumentException("usage delta must not be negative");
        }
        Objects.requireNonNull(now, "now must not be null");
        long nextTokens = Math.addExact(tokensUsed, tokenDelta);
        long nextTime = Math.addExact(timeUsedSeconds, timeDeltaSeconds);
        GoalStatus nextStatus = status;
        if (status == GoalStatus.ACTIVE && tokenBudget != null && nextTokens >= tokenBudget) {
            nextStatus = GoalStatus.BUDGET_LIMITED;
        }
        if (tokenDelta == 0 && timeDeltaSeconds == 0 && nextStatus == status) {
            return this;
        }
        return new ThreadGoal(
                goalId,
                threadId,
                revision + 1,
                objective,
                nextStatus,
                tokenBudget,
                nextTokens,
                nextTime,
                createdAt,
                now
        );
    }

    /**
     * 返回可供 Step Context 保存的身份与修订栅栏。
     *
     * @return 当前 Goal 栅栏
     */
    public GoalRevisionFence fence() {
        return new GoalRevisionFence(goalId, revision);
    }

    /**
     * 校验并规范化非空文本字段。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return normalized;
    }
}
