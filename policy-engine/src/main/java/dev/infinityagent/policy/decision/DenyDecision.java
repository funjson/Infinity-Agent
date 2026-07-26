package dev.infinityagent.policy.decision;

import java.util.Objects;

/**
 * 表示策略拒绝工具调用且不能进入派发边界。
 */
public record DenyDecision(
        String reasonCode,
        String modelVisibleMessage
) implements PolicyDecision {
    /**
     * 校验原因码和可反馈给模型的稳定消息。
     */
    public DenyDecision {
        reasonCode = requireText(reasonCode, "reasonCode");
        modelVisibleMessage = requireText(modelVisibleMessage, "modelVisibleMessage");
    }

    /**
     * 规范化非空文本字段。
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
