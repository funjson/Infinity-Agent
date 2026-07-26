package dev.infinityagent.runtime.tool;

import dev.infinityagent.policy.ToolPolicyEngine;
import dev.infinityagent.policy.approval.ApprovalDecision;
import dev.infinityagent.policy.approval.ApprovalDecisionPort;
import dev.infinityagent.policy.approval.ApprovalOutcome;
import dev.infinityagent.policy.approval.ApprovalRequest;
import dev.infinityagent.policy.approval.ApprovalRequestPort;
import dev.infinityagent.policy.authorization.ToolAuthorizationPlanner;
import dev.infinityagent.policy.authorization.ToolAuthorizationRequest;
import dev.infinityagent.policy.decision.AllowDecision;
import dev.infinityagent.policy.decision.AskDecision;
import dev.infinityagent.policy.decision.DenyDecision;
import dev.infinityagent.policy.decision.PolicyDecision;
import dev.infinityagent.runtime.exception.ApprovalRequiredException;
import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.definition.ToolSideEffect;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 在工具派发边界之前执行动态授权、审批恢复和模型可见拒绝。
 *
 * <p>该层对应 Codex Tool Orchestrator 中 Approval 与 Tool Runtime 之间的边界。Policy
 * 只决定是否允许，Sandbox 独立实施技术能力限制；用户批准绝不能扩大 Sandbox。</p>
 */
public final class ToolAuthorizationRuntime {
    private final ToolPolicyEngine policyEngine;
    private final ApprovalRequestPort requestPort;
    private final ApprovalDecisionPort decisionPort;
    private final Clock clock;
    private final boolean testCatalogTrust;

    /** 创建生产授权运行时。 */
    public ToolAuthorizationRuntime(
            ToolPolicyEngine policyEngine,
            ApprovalRequestPort requestPort,
            ApprovalDecisionPort decisionPort,
            Clock clock
    ) {
        this(policyEngine, requestPort, decisionPort, clock, false);
    }

    /** 创建仅供确定性 Runtime 测试使用的目录信任模式。 */
    public static ToolAuthorizationRuntime trustCatalogForTests() {
        return new ToolAuthorizationRuntime(null, null, null, Clock.systemUTC(), true);
    }

    /** 创建授权运行时并显式区分生产策略与测试目录信任。 */
    private ToolAuthorizationRuntime(
            ToolPolicyEngine policyEngine,
            ApprovalRequestPort requestPort,
            ApprovalDecisionPort decisionPort,
            Clock clock,
            boolean testCatalogTrust
    ) {
        this.testCatalogTrust = testCatalogTrust;
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
        if (testCatalogTrust) {
            this.policyEngine = policyEngine;
            this.requestPort = requestPort;
            this.decisionPort = decisionPort;
        } else {
            this.policyEngine = Objects.requireNonNull(policyEngine, "policyEngine 不能为空");
            this.requestPort = Objects.requireNonNull(requestPort, "requestPort 不能为空");
            this.decisionPort = Objects.requireNonNull(decisionPort, "decisionPort 不能为空");
        }
    }

    /**
     * 对一个尚未派发的工具调用作出最终授权裁决。
     *
     * @return 允许时返回空；策略拒绝或审批拒绝时返回模型可见 Tool Result
     * @throws ApprovalRequiredException 审批尚未决定且任务已经持久化挂起
     */
    public Optional<ToolResult> authorize(
            AgentTool tool,
            ToolCall call,
            ToolContext context,
            int taskAttempt
    ) {
        Objects.requireNonNull(tool, "tool 不能为空");
        Objects.requireNonNull(call, "call 不能为空");
        Objects.requireNonNull(context, "context 不能为空");
        if (taskAttempt <= 0) {
            throw new IllegalArgumentException("taskAttempt 必须大于零");
        }
        if (testCatalogTrust) {
            return Optional.empty();
        }
        if (!(tool instanceof ToolAuthorizationPlanner planner)) {
            // 低风险只读工具与 Runtime 自身状态工具可以依赖受信任注册目录。后者只更新
            // Goal/Plan 等带 CAS 的内部事实，不获得文件、进程、网络或外部系统权限。
            // 其他可能产生外部副作用的工具若没有参数级 Planner 必须失败关闭。
            if (tool.definition().sideEffect() == ToolSideEffect.READ_ONLY
                    || tool.definition().sideEffect() == ToolSideEffect.RUNTIME_STATE_WRITE) {
                return Optional.empty();
            }
            return Optional.of(ToolResult.modelVisibleFailure(
                    call.callId(),
                    "AUTHORIZATION_PLANNER_MISSING",
                    "工具缺少动态授权计划，未进入执行边界"
            ));
        }

        ToolAuthorizationRequest authorization = planner.planAuthorization(call, context);
        PolicyDecision decision = policyEngine.evaluate(authorization);
        if (decision instanceof AllowDecision) {
            return Optional.empty();
        }
        if (decision instanceof DenyDecision denied) {
            return Optional.of(ToolResult.modelVisibleFailure(
                    call.callId(),
                    denied.reasonCode(),
                    denied.modelVisibleMessage()
            ));
        }
        AskDecision ask = (AskDecision) decision;
        ApprovalRequest request = new ApprovalRequest(
                approvalRequestId(authorization, taskAttempt),
                context.threadId(),
                context.turnId(),
                context.taskId(),
                taskAttempt,
                context.stepId(),
                call.callId(),
                call.toolName(),
                authorization.argumentsHash(),
                context.workspaceRevision(),
                authorization.permissionProfileFingerprint(),
                ask.requirement(),
                clock.instant()
        );
        ApprovalRequest persisted = requestPort.savePending(request);
        Optional<ApprovalDecision> existing = decisionPort.findByRequestId(persisted.id());
        if (existing.isEmpty()) {
            throw new ApprovalRequiredException(persisted);
        }
        ApprovalDecision approval = existing.orElseThrow();
        if (approval.outcome() == ApprovalOutcome.APPROVE) {
            return Optional.empty();
        }
        return Optional.of(ToolResult.modelVisibleFailure(
                call.callId(),
                approval.outcome() == ApprovalOutcome.CANCEL
                        ? "APPROVAL_CANCELLED"
                        : "APPROVAL_DECLINED",
                "用户未授权当前工具调用"
        ));
    }

    /** 根据完整授权绑定事实生成跨恢复稳定的审批请求标识。 */
    private static UUID approvalRequestId(ToolAuthorizationRequest request, int taskAttempt) {
        ToolContext context = request.context();
        String canonical = context.taskId() + "\n" + taskAttempt + "\n"
                + context.stepId() + "\n" + request.call().callId() + "\n"
                + request.argumentsHash() + "\n" + context.workspaceRevision() + "\n"
                + request.permissionProfileFingerprint();
        return UUID.nameUUIDFromBytes(canonical.getBytes(StandardCharsets.UTF_8));
    }
}
