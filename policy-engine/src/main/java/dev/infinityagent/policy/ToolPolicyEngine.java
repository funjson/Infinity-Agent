package dev.infinityagent.policy;

import dev.infinityagent.policy.authorization.ToolAuthorizationRequest;
import dev.infinityagent.policy.decision.PolicyDecision;

/**
 * 根据工具真实调用参数、请求权限和运行上下文作出动态授权决定。
 *
 * <p>实现只能返回策略结论，不能直接执行工具、修改任务状态或扩大 Sandbox 权限。</p>
 */
@FunctionalInterface
public interface ToolPolicyEngine {
    /**
     * 评估一次尚未跨过派发边界的工具调用。
     *
     * @param request 已完成参数解析和权限归一化的授权请求
     * @return 允许、拒绝或请求人工审批的确定结论
     */
    PolicyDecision evaluate(ToolAuthorizationRequest request);
}
