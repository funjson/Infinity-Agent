package dev.infinityagent.domain.transcript;

import java.util.Objects;

/**
 * 描述一条不透明供应商状态的持久化归属信息。
 *
 * <p>agent-domain 不依赖 model-spi，因此协议使用稳定字符串保存，由 Runtime 映射回
 * {@code ModelProtocol}。正文仍保存在 Transcript content 中。</p>
 *
 * @param providerId 供应商标识
 * @param providerProtocol 线协议名称
 * @param stateType 状态类型
 * @param replayable 是否允许回放
 */
public record ProviderStateRef(
        String providerId,
        String providerProtocol,
        String stateType,
        boolean replayable
) {
    /**
     * 校验供应商状态归属字段非空。
     */
    public ProviderStateRef {
        providerId = requireText(providerId, "providerId");
        providerProtocol = requireText(providerProtocol, "providerProtocol");
        stateType = requireText(stateType, "stateType");
    }

    /**
     * 校验文本字段非空。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
