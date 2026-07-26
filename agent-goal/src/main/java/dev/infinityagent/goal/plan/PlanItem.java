package dev.infinityagent.goal.plan;

import java.util.Objects;

/**
 * 表示 update_plan 完整快照中的一个步骤。
 *
 * @param step 面向用户的简短步骤说明
 * @param status 当前步骤状态
 */
public record PlanItem(String step, PlanItemStatus status) {

    /**
     * 校验步骤说明非空且状态存在。
     */
    public PlanItem {
        step = requireText(step, "step");
        Objects.requireNonNull(status, "status must not be null");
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
