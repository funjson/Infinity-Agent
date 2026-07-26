package dev.infinityagent.appserver.protocol;

import java.util.Objects;

/**
 * 描述正在连接 App Server 的客户端名称与版本。
 *
 * @param name 客户端稳定名称
 * @param version 客户端版本
 */
public record ClientInfo(String name, String version) {
    /** 校验客户端标识，避免匿名连接进入协议状态机。 */
    public ClientInfo {
        name = requireText(name, "name");
        version = requireText(version, "version");
    }

    /** 规范化非空白协议文本。 */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
