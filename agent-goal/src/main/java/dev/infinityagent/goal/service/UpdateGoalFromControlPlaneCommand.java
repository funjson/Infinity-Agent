package dev.infinityagent.goal.service;

import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.goal.model.GoalStatus;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 表示控制面针对已有 Thread Goal 发起的部分更新命令。
 *
 * <p>该命令对应 Codex App Server `thread/goal/set` 的已有 Goal 更新语义：省略的字段保持
 * 不变。Infinity 不使用该命令隐式创建 Goal；当前不存在 Goal 时由 Store 返回 NOT_FOUND，
 * 创建必须改用明确的 {@link CreateGoalCommand} 入口。</p>
 *
 * @param threadId 目标所属 Thread
 * @param expectedFence 控制面读取到的 Goal 身份与 revision
 * @param objective 可选的新目标正文；为空表示保持不变
 * @param status 可选的新公开状态；为空表示保持不变
 * @param tokenBudget 可选的新 Token 预算；为空表示保持不变
 */
public record UpdateGoalFromControlPlaneCommand(
        UUID threadId,
        GoalRevisionFence expectedFence,
        Optional<String> objective,
        Optional<GoalStatus> status,
        Optional<Long> tokenBudget
) {

    /**
     * 校验部分更新至少包含一个字段，并把目标正文规范化为稳定的 CAS 输入。
     */
    public UpdateGoalFromControlPlaneCommand {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(expectedFence, "expectedFence must not be null");
        Objects.requireNonNull(objective, "objective must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(tokenBudget, "tokenBudget must not be null");

        objective = objective.map(value -> normalizeObjective(value));
        tokenBudget.ifPresent(value -> {
            if (value < 1) {
                throw new IllegalArgumentException("tokenBudget must be positive when present");
            }
        });
        if (objective.isEmpty() && status.isEmpty() && tokenBudget.isEmpty()) {
            throw new IllegalArgumentException("goal update must contain at least one field");
        }
    }

    /**
     * 去除目标正文首尾空白并拒绝空目标，保证重试时生成相同的稳定事件键。
     */
    private static String normalizeObjective(String value) {
        Objects.requireNonNull(value, "objective value must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("objective must not be blank");
        }
        return normalized;
    }
}
