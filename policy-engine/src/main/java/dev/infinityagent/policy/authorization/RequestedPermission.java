package dev.infinityagent.policy.authorization;

import java.util.Objects;

/**
 * 描述工具根据实际参数解析出的单项精确权限。
 *
 * <p>{@code resource} 可能包含路径、域名或外部资源标识，属于授权事实，
 * 可以持久化并展示给审批人，但禁止直接写入日志。</p>
 */
public record RequestedPermission(
        PermissionKind kind,
        String action,
        String resource
) {
    /**
     * 校验权限类型、动作和资源标识，避免空权限进入审批键计算。
     */
    public RequestedPermission {
        Objects.requireNonNull(kind, "kind must not be null");
        action = requireText(action, "action");
        resource = requireText(resource, "resource");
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
