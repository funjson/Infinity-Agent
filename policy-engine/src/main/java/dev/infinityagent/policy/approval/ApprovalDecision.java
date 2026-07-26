package dev.infinityagent.policy.approval;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示审批人针对一个持久化请求提交的不可变决定。
 */
public record ApprovalDecision(
        UUID requestId,
        ApprovalOutcome outcome,
        ApprovalScope scope,
        String decidedBy,
        Instant decidedAt
) {
    /**
     * 校验审批请求标识、授权范围、决定人和决定时间。
     */
    public ApprovalDecision {
        Objects.requireNonNull(requestId, "requestId must not be null");
        Objects.requireNonNull(outcome, "outcome must not be null");
        Objects.requireNonNull(scope, "scope must not be null");
        decidedBy = requireText(decidedBy, "decidedBy");
        Objects.requireNonNull(decidedAt, "decidedAt must not be null");
        if (outcome != ApprovalOutcome.APPROVE && scope != ApprovalScope.CALL) {
            throw new IllegalArgumentException("decline and cancel decisions must use CALL scope");
        }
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
