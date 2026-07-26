package dev.infinityagent.appserver.protocol;

import java.util.Objects;

/**
 * 表示 App Server 向可信客户端公开的脱敏模型目录项。
 *
 * @param providerId 已启用供应商标识
 * @param modelId 已登记模型标识
 * @param protocol 线协议名称
 * @param capabilities 客户端安全能力摘要
 */
public record ModelView(
        String providerId,
        String modelId,
        String protocol,
        ModelCapabilitiesView capabilities
) {
    /** 校验目录项完整，不允许空标识进入客户端选择器。 */
    public ModelView {
        providerId = requireText(providerId, "providerId");
        modelId = requireText(modelId, "modelId");
        protocol = requireText(protocol, "protocol");
        Objects.requireNonNull(capabilities, "capabilities 不能为空");
    }

    /** 校验文本字段并返回稳定的去空白表示。 */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
