package dev.infinityagent.goal.service;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示创建 Thread Goal 的应用命令。
 *
 * @param threadId 目标所属 Thread
 * @param objective 用户明确给出的目标正文
 * @param tokenBudget 仅在用户明确要求预算时设置的 Token 预算
 */
public record CreateGoalCommand(
        UUID threadId,
        String objective,
        Long tokenBudget
) {

    /**
     * 校验创建目标所需的 Thread、目标正文和可选预算。
     */
    public CreateGoalCommand {
        Objects.requireNonNull(threadId, "threadId must not be null");
        objective = requireText(objective, "objective");
        if (tokenBudget != null && tokenBudget < 1) {
            throw new IllegalArgumentException("tokenBudget must be positive when present");
        }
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
