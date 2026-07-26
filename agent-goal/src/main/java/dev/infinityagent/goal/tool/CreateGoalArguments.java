package dev.infinityagent.goal.tool;

import java.util.Objects;

/**
 * 表示 create_goal 工具的模型可见参数。
 *
 * @param objective 需要追踪的具体目标
 * @param tokenBudget 仅在用户明确给出预算时填写的 Token 预算
 */
public record CreateGoalArguments(String objective, Long tokenBudget) {

    /**
     * 校验目标正文和可选预算；是否属于显式用户请求由独立授权端口判断。
     */
    public CreateGoalArguments {
        Objects.requireNonNull(objective, "objective must not be null");
        objective = objective.trim();
        if (objective.isEmpty()) {
            throw new IllegalArgumentException("objective must not be blank");
        }
        if (tokenBudget != null && tokenBudget < 1) {
            throw new IllegalArgumentException("tokenBudget must be positive when present");
        }
    }
}
