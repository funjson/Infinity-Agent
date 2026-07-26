package dev.infinityagent.goal.tool;

import dev.infinityagent.goal.model.GoalStatus;

import java.util.Objects;

/**
 * 表示 update_goal 工具的模型可见参数。
 *
 * @param status 模型请求写入的 Goal 状态
 */
public record UpdateGoalArguments(GoalStatus status) {

    /**
     * 校验状态存在；模型可写状态范围由 GoalService 统一执行。
     */
    public UpdateGoalArguments {
        Objects.requireNonNull(status, "status must not be null");
    }
}
