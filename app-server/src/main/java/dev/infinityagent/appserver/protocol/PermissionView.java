package dev.infinityagent.appserver.protocol;

import java.util.Objects;

/**
 * 描述审批界面可展示的一项精确权限。
 *
 * @param kind 权限类别
 * @param action 动作
 * @param resource 受影响资源
 */
public record PermissionView(String kind, String action, String resource) {
    /** 校验权限三元组。 */
    public PermissionView {
        Objects.requireNonNull(kind, "kind 不能为空");
        Objects.requireNonNull(action, "action 不能为空");
        Objects.requireNonNull(resource, "resource 不能为空");
    }
}
