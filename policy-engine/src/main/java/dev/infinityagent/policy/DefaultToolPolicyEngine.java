package dev.infinityagent.policy;

import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.policy.approval.ApprovalRequirement;
import dev.infinityagent.policy.approval.ApprovalScope;
import dev.infinityagent.policy.authorization.PermissionKind;
import dev.infinityagent.policy.authorization.ToolAuthorizationRequest;
import dev.infinityagent.policy.decision.AllowDecision;
import dev.infinityagent.policy.decision.AskDecision;
import dev.infinityagent.policy.decision.DenyDecision;
import dev.infinityagent.policy.decision.PolicyDecision;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;

import java.util.Objects;

/**
 * 提供与 Codex 审批语义对齐的保守默认工具策略。
 *
 * <p>该实现只决定是否允许、拒绝或询问。Sandbox 仍然独立限制文件、网络和进程能力，
 * 用户批准不能使工具越过 Sandbox。具体命令、路径和域名风险由工具处理器在构造
 * {@link ToolAuthorizationRequest} 时完成动态分析。</p>
 */
public final class DefaultToolPolicyEngine implements ToolPolicyEngine {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(DefaultToolPolicyEngine.class);

    private final ApprovalMode approvalMode;

    /**
     * 使用指定审批模式创建默认策略引擎。
     *
     * @param approvalMode 是否以及何时允许询问用户
     */
    public DefaultToolPolicyEngine(ApprovalMode approvalMode) {
        this.approvalMode = Objects.requireNonNull(approvalMode, "approvalMode must not be null");
    }

    /**
     * 根据动态权限、有效风险和审批模式作出确定授权决定。
     */
    @Override
    public PolicyDecision evaluate(ToolAuthorizationRequest request) {
        Objects.requireNonNull(request, "request must not be null");

        PolicyDecision decision;
        if (declaredReadOnlyButRequestsMutation(request)) {
            // READ_ONLY 是工具目录对 Runtime 的安全承诺。实际参数解析出写、进程或网络权限时，
            // 不能通过询问用户修复元数据冲突，否则并行栅栏和恢复策略都会基于错误事实运行。
            decision = new DenyDecision(
                    "READ_ONLY_PERMISSION_ESCALATION",
                    "Tool metadata does not permit the requested side effect"
            );
        } else if (requiresHumanApproval(request)) {
            decision = approvalMode == ApprovalMode.NEVER
                    ? new DenyDecision(
                            "APPROVAL_DISABLED",
                            "The operation requires approval, but approval is disabled"
                    )
                    : ask(request, "DYNAMIC_APPROVAL_REQUIRED");
        } else if (approvalMode == ApprovalMode.UNTRUSTED && !isLowRiskRead(request)) {
            decision = ask(request, "UNTRUSTED_OPERATION");
        } else {
            decision = new AllowDecision("BASELINE_POLICY_ALLOWED");
        }

        logDecision(request, decision);
        return decision;
    }

    /**
     * 判断只读工具是否请求了超出读取范围的真实权限。
     */
    private static boolean declaredReadOnlyButRequestsMutation(ToolAuthorizationRequest request) {
        return request.definition().sideEffect() == ToolSideEffect.READ_ONLY
                && request.permissions().stream()
                .anyMatch(permission -> permission.kind() != PermissionKind.WORKSPACE_READ);
    }

    /**
     * 判断动态事实是否必须经过人工审批。
     *
     * <p>HIGH/CRITICAL 风险、网络和外部系统写入默认要求审批。
     * PROCESS_EXECUTION 和 WORKSPACE_WRITE 可以由参数分析器按具体命令或路径提升风险。</p>
     */
    private static boolean requiresHumanApproval(ToolAuthorizationRequest request) {
        if (request.approvalRequired() || request.effectiveRisk().ordinal() >= ToolRisk.HIGH.ordinal()) {
            return true;
        }
        return request.permissions().stream().anyMatch(permission ->
                permission.kind() == PermissionKind.NETWORK_ACCESS
                        || permission.kind() == PermissionKind.EXTERNAL_SYSTEM_WRITE
        );
    }

    /**
     * 判断请求是否属于可以在 UNTRUSTED 模式自动执行的低风险只读操作。
     */
    private static boolean isLowRiskRead(ToolAuthorizationRequest request) {
        return request.definition().sideEffect() == ToolSideEffect.READ_ONLY
                && request.effectiveRisk() == ToolRisk.LOW;
    }

    /**
     * 根据动态请求创建仅限当前调用的审批要求。
     */
    private static AskDecision ask(ToolAuthorizationRequest request, String reasonCode) {
        ApprovalRequirement requirement = new ApprovalRequirement(
                request.approvalKeys(),
                request.permissions(),
                ApprovalScope.CALL,
                request.userVisibleSummary()
        );
        return new AskDecision(reasonCode, requirement);
    }

    /**
     * 写入不含工具参数、资源路径、审批键和展示摘要的安全策略事件。
     */
    private void logDecision(ToolAuthorizationRequest request, PolicyDecision decision) {
        AgentLogContext context = AgentLogContext.task(
                request.context().threadId(),
                request.context().turnId(),
                request.context().taskId()
        ).withStep(request.context().stepId()).withToolCall(request.call().callId());
        LOGGER.info(
                "infinity.agent.policy.evaluated",
                context,
                "mode=" + approvalMode
                        + " decision=" + decision.getClass().getSimpleName()
                        + " reasonCode=" + decision.reasonCode()
                        + " risk=" + request.effectiveRisk()
                        + " sideEffect=" + request.definition().sideEffect()
                        + " permissionCount=" + request.permissions().size()
        );
    }
}
