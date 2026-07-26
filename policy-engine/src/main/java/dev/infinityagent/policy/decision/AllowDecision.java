package dev.infinityagent.policy.decision;

import java.util.Objects;

/**
 * 表示策略允许 Runtime 继续进入 Sandbox 派发流程。
 */
public record AllowDecision(String reasonCode) implements PolicyDecision {
    /**
     * 校验机器可读原因码。
     */
    public AllowDecision {
        reasonCode = requireCode(reasonCode);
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
