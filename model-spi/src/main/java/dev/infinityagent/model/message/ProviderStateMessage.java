package dev.infinityagent.model.message;

import dev.infinityagent.model.protocol.ModelProtocol;

import java.util.Objects;

/**
 * 保存供应商要求在下一轮原样回放的不透明模型状态。
 *
 * <p>典型内容包括 Responses reasoning item 和 DeepSeek {@code reasoning_content}。
 * Runtime 不解释载荷，只保证顺序、归属和可回放标记不丢失。</p>
 *
 * @param providerId 状态所属供应商
 * @param protocol 状态所属线协议
 * @param stateType 状态类型
 * @param rawPayload 原始 JSON 载荷
 * @param replayable 是否允许回放给同一供应商和协议
 */
public record ProviderStateMessage(
        String providerId,
        ModelProtocol protocol,
        String stateType,
        String rawPayload,
        boolean replayable
) implements ModelMessage {
    /**
     * 校验供应商状态的归属与原始载荷。
     */
    public ProviderStateMessage {
        providerId = requireText(providerId, "providerId");
        Objects.requireNonNull(protocol, "protocol 不能为空");
        stateType = requireText(stateType, "stateType");
        rawPayload = requireText(rawPayload, "rawPayload");
    }

    /**
     * 供应商状态是助手输出的一部分，因此使用助手角色参与历史编译。
     *
     * @return 助手角色
     */
    @Override
    public ModelRole role() {
        return ModelRole.ASSISTANT;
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
