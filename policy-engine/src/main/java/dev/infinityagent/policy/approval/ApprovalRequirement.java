package dev.infinityagent.policy.approval;

import dev.infinityagent.policy.authorization.RequestedPermission;

import java.util.List;
import java.util.Objects;

/**
 * 保存一次 ASK 决定需要交给审批流程的精确权限和展示信息。
 */
public record ApprovalRequirement(
        List<ApprovalKey> keys,
        List<RequestedPermission> permissions,
        ApprovalScope suggestedScope,
        String userVisibleSummary
) {
    /**
     * 复制并校验审批键、权限和建议范围，防止调用方在评估完成后修改授权事实。
     */
    public ApprovalRequirement {
        keys = List.copyOf(Objects.requireNonNull(keys, "keys must not be null"));
        permissions = List.copyOf(Objects.requireNonNull(permissions, "permissions must not be null"));
        Objects.requireNonNull(suggestedScope, "suggestedScope must not be null");
        userVisibleSummary = requireText(userVisibleSummary, "userVisibleSummary");
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("keys must not be empty");
        }
        if (permissions.isEmpty()) {
            throw new IllegalArgumentException("permissions must not be empty");
        }
        if (keys.stream().distinct().count() != keys.size()) {
            throw new IllegalArgumentException("keys must not contain duplicates");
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
