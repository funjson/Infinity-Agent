package dev.infinityagent.goal.store;

import dev.infinityagent.goal.model.ThreadGoal;

import java.util.Objects;
import java.util.Optional;

/**
 * 封装 Goal 条件写入结果及写入后或冲突时的当前快照。
 *
 * @param status 写入状态
 * @param currentGoal 当前 Goal；清除成功或不存在时为空
 */
public record GoalWriteResult(GoalWriteStatus status, Optional<ThreadGoal> currentGoal) {

    /**
     * 校验状态与可选快照对象存在。
     */
    public GoalWriteResult {
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(currentGoal, "currentGoal must not be null");
    }

    /**
     * 创建携带当前 Goal 的成功结果。
     */
    public static GoalWriteResult applied(ThreadGoal goal) {
        return new GoalWriteResult(GoalWriteStatus.APPLIED, Optional.of(goal));
    }

    /**
     * 创建清除成功结果。
     */
    public static GoalWriteResult cleared() {
        return new GoalWriteResult(GoalWriteStatus.APPLIED, Optional.empty());
    }

    /**
     * 创建不存在结果。
     */
    public static GoalWriteResult notFound() {
        return new GoalWriteResult(GoalWriteStatus.NOT_FOUND, Optional.empty());
    }

    /**
     * 创建携带当前 Goal 的并发冲突结果。
     */
    public static GoalWriteResult conflict(ThreadGoal currentGoal) {
        return new GoalWriteResult(GoalWriteStatus.CONFLICT, Optional.of(currentGoal));
    }
}
