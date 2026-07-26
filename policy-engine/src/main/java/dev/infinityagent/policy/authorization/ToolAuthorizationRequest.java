package dev.infinityagent.policy.authorization;

import dev.infinityagent.policy.approval.ApprovalKey;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;

import java.util.List;
import java.util.Objects;

/**
 * 汇总工具处理器完成参数解析后交给策略引擎的动态授权事实。
 *
 * <p>静态工具风险只是下限。工具处理器必须根据真实参数提升
 * {@code effectiveRisk}，并把精确资源整理为权限和审批键。</p>
 */
public record ToolAuthorizationRequest(
        ToolDefinition definition,
        ToolCall call,
        ToolContext context,
        ToolRisk effectiveRisk,
        List<RequestedPermission> permissions,
        List<ApprovalKey> approvalKeys,
        boolean approvalRequired,
        String argumentsHash,
        String permissionProfileFingerprint,
        String userVisibleSummary
) {
    /**
     * 固化动态授权请求并检查风险不能低于工具声明的静态风险。
     */
    public ToolAuthorizationRequest {
        Objects.requireNonNull(definition, "definition must not be null");
        Objects.requireNonNull(call, "call must not be null");
        Objects.requireNonNull(context, "context must not be null");
        Objects.requireNonNull(effectiveRisk, "effectiveRisk must not be null");
        permissions = List.copyOf(Objects.requireNonNull(permissions, "permissions must not be null"));
        approvalKeys = Objects.requireNonNull(approvalKeys, "approvalKeys must not be null")
                .stream()
                .sorted()
                .distinct()
                .toList();
        argumentsHash = requireText(argumentsHash, "argumentsHash");
        permissionProfileFingerprint = requireText(
                permissionProfileFingerprint,
                "permissionProfileFingerprint"
        );
        userVisibleSummary = requireText(userVisibleSummary, "userVisibleSummary");
        if (!definition.name().equals(call.toolName())) {
            throw new IllegalArgumentException("tool definition and call name must match");
        }
        if (effectiveRisk.ordinal() < definition.defaultRisk().ordinal()) {
            throw new IllegalArgumentException("effectiveRisk must not be lower than defaultRisk");
        }
        if ((approvalRequired || effectiveRisk != ToolRisk.LOW) && approvalKeys.isEmpty()) {
            throw new IllegalArgumentException("approvalKeys must not be empty for elevated operations");
        }
        if ((approvalRequired || effectiveRisk != ToolRisk.LOW) && permissions.isEmpty()) {
            throw new IllegalArgumentException("permissions must not be empty for elevated operations");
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
