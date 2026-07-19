package dev.infinityagent.model.output;

import dev.infinityagent.model.protocol.ModelProtocol;

import java.util.Objects;

/**
 * 表示模型响应中需要按原始顺序持久化的供应商私有状态。
 *
 * @param providerId 状态所属供应商
 * @param protocol 状态所属线协议
 * @param stateType 状态类型
 * @param rawPayload 原始 JSON 载荷
 * @param replayable 是否允许回放
 */
public record ModelProviderStateOutput(
        String providerId,
        ModelProtocol protocol,
        String stateType,
        String rawPayload,
        boolean replayable
) implements ModelOutput {
    /**
     * 校验供应商状态完整，并保留原始载荷供下一轮协议适配器重建消息。
     */
    public ModelProviderStateOutput {
        providerId = requireText(providerId, "providerId");
        Objects.requireNonNull(protocol, "protocol 不能为空");
        stateType = requireText(stateType, "stateType");
        rawPayload = requireText(rawPayload, "rawPayload");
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
