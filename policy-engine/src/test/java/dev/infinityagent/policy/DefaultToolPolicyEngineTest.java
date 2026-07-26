package dev.infinityagent.policy;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.policy.approval.ApprovalKey;
import dev.infinityagent.policy.authorization.PermissionKind;
import dev.infinityagent.policy.authorization.RequestedPermission;
import dev.infinityagent.policy.authorization.ToolAuthorizationRequest;
import dev.infinityagent.policy.decision.AllowDecision;
import dev.infinityagent.policy.decision.AskDecision;
import dev.infinityagent.policy.decision.DenyDecision;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * 验证默认策略引擎的动态风险和审批模式分支。
 */
class DefaultToolPolicyEngineTest {
    /**
     * 验证低风险只读工具在最保守模式下仍可自动执行。
     */
    @Test
    void shouldAllowLowRiskReadInUntrustedMode() {
        ToolAuthorizationRequest request = request(
                ToolSideEffect.READ_ONLY,
                ToolRisk.LOW,
                ToolRisk.LOW,
                List.of(new RequestedPermission(PermissionKind.WORKSPACE_READ, "read", "README.md")),
                List.of(),
                false
        );

        assertInstanceOf(
                AllowDecision.class,
                new DefaultToolPolicyEngine(ApprovalMode.UNTRUSTED).evaluate(request)
        );
    }

    /**
     * 验证 UNTRUSTED 模式会暂停 Workspace 写操作并请求审批。
     */
    @Test
    void shouldAskForWorkspaceWriteInUntrustedMode() {
        ToolAuthorizationRequest request = request(
                ToolSideEffect.WORKSPACE_WRITE,
                ToolRisk.MEDIUM,
                ToolRisk.MEDIUM,
                List.of(new RequestedPermission(PermissionKind.WORKSPACE_WRITE, "update", "src/App.java")),
                List.of(new ApprovalKey("workspace-path", "src/App.java")),
                false
        );

        assertInstanceOf(
                AskDecision.class,
                new DefaultToolPolicyEngine(ApprovalMode.UNTRUSTED).evaluate(request)
        );
    }

    /**
     * 验证 ON_REQUEST 模式允许未被动态分析提升风险的受控进程。
     */
    @Test
    void shouldAllowControlledProcessInOnRequestMode() {
        ToolAuthorizationRequest request = request(
                ToolSideEffect.PROCESS_EXECUTION,
                ToolRisk.MEDIUM,
                ToolRisk.MEDIUM,
                List.of(new RequestedPermission(PermissionKind.PROCESS_EXECUTION, "execute", "mvn")),
                List.of(new ApprovalKey("program", "mvn")),
                false
        );

        assertInstanceOf(
                AllowDecision.class,
                new DefaultToolPolicyEngine(ApprovalMode.ON_REQUEST).evaluate(request)
        );
    }

    /**
     * 验证 NEVER 模式不会静默放行需要人工确认的网络请求。
     */
    @Test
    void shouldDenyNetworkWhenApprovalIsDisabled() {
        ToolAuthorizationRequest request = request(
                ToolSideEffect.NETWORK_ACCESS,
                ToolRisk.HIGH,
                ToolRisk.HIGH,
                List.of(new RequestedPermission(PermissionKind.NETWORK_ACCESS, "connect", "example.invalid")),
                List.of(new ApprovalKey("network-host", "example.invalid")),
                true
        );

        assertInstanceOf(
                DenyDecision.class,
                new DefaultToolPolicyEngine(ApprovalMode.NEVER).evaluate(request)
        );
    }

    /**
     * 验证工具目录声明为只读时，参数解析出的写权限会被直接拒绝。
     */
    @Test
    void shouldDenyPermissionEscalationFromReadOnlyDefinition() {
        ToolAuthorizationRequest request = request(
                ToolSideEffect.READ_ONLY,
                ToolRisk.LOW,
                ToolRisk.LOW,
                List.of(new RequestedPermission(PermissionKind.WORKSPACE_WRITE, "update", "README.md")),
                List.of(),
                false
        );

        assertInstanceOf(
                DenyDecision.class,
                new DefaultToolPolicyEngine(ApprovalMode.ON_REQUEST).evaluate(request)
        );
    }

    /**
     * 创建具有稳定关联标识的授权请求，避免各用例重复领域对象装配代码。
     */
    private static ToolAuthorizationRequest request(
            ToolSideEffect sideEffect,
            ToolRisk defaultRisk,
            ToolRisk effectiveRisk,
            List<RequestedPermission> permissions,
            List<ApprovalKey> approvalKeys,
            boolean approvalRequired
    ) {
        ToolDefinition definition = new ToolDefinition(
                "test_tool",
                "测试工具",
                "{\"type\":\"object\"}",
                sideEffect,
                defaultRisk
        );
        ToolCall call = new ToolCall("call-1", "test_tool", "{}");
        ToolContext context = new ToolContext(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "snapshot-fingerprint",
                "workspace-revision",
                1,
                CancellationSignal.NONE
        );
        return new ToolAuthorizationRequest(
                definition,
                call,
                context,
                effectiveRisk,
                permissions,
                approvalKeys,
                approvalRequired,
                "arguments-hash",
                "permission-profile-fingerprint",
                "测试工具请求执行受控操作"
        );
    }
}
