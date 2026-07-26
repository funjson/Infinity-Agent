package dev.infinityagent.appserver.protocol;

import java.util.Objects;

/**
 * 描述客户端对服务端审批请求的回答。
 *
 * @param outcome APPROVE、DENY 或 CANCEL
 * @param scope 当前阶段只接受 CALL
 */
public record ApprovalDecisionParams(String outcome, String scope) {
    /** 校验决定文本；领域层仍会执行最终状态与范围校验。 */
    public ApprovalDecisionParams {
        Objects.requireNonNull(outcome, "outcome 不能为空");
        Objects.requireNonNull(scope, "scope 不能为空");
    }
}
