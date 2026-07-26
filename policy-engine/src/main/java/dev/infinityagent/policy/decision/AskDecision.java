package dev.infinityagent.policy.decision;

import dev.infinityagent.policy.approval.ApprovalRequirement;

import java.util.Objects;

/**
 * 表示工具调用必须持久化审批请求并挂起任务，尚未获得执行授权。
 */
public record AskDecision(
        String reasonCode,
        ApprovalRequirement requirement
) implements PolicyDecision {
    /**
     * 校验原因码和审批要求。
     */
    public AskDecision {
        reasonCode = requireCode(reasonCode);
        Objects.requireNonNull(requirement, "requirement must not be null");
    }

    /**
     * 规范化原因码并拒绝空值。
     */
    private static String requireCode(String value) {
        Objects.requireNonNull(value, "reasonCode must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("reasonCode must not be blank");
        }
        return normalized;
    }
}
