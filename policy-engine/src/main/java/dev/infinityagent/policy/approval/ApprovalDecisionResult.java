package dev.infinityagent.policy.approval;

import java.util.Objects;

/**
 * 返回审批决定端口的幂等写入状态和最终有效决定。
 */
public record ApprovalDecisionResult(
        ApprovalDecisionStatus status,
        ApprovalDecision effectiveDecision
) {
    /**
     * 校验结果状态，并要求成功或冲突结果携带数据库中的最终决定。
     */
    public ApprovalDecisionResult {
        Objects.requireNonNull(status, "status must not be null");
        if ((status == ApprovalDecisionStatus.APPLIED
                || status == ApprovalDecisionStatus.ALREADY_APPLIED
                || status == ApprovalDecisionStatus.CONFLICT)
                && effectiveDecision == null) {
            throw new IllegalArgumentException("effectiveDecision is required for decided status");
        }
    }
}
