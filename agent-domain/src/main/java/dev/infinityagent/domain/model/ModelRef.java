package dev.infinityagent.domain.model;

import java.util.Objects;

/**
 * 标识任务使用的模型供应商和模型名称。
 */
public record ModelRef(String providerId, String modelId) {
    /** 与 MySQL {@code agent_thread.provider_id VARCHAR(100)} 对齐的最大长度。 */
    public static final int MAX_PROVIDER_ID_LENGTH = 100;
    /** 与 MySQL {@code agent_thread.model_id VARCHAR(200)} 对齐的最大长度。 */
    public static final int MAX_MODEL_ID_LENGTH = 200;

    /**
     * 校验模型供应商标识和模型标识，去除首尾空白并保持与持久化字段相同的长度边界。
     */
    public ModelRef {
        providerId = requireText(providerId, "providerId", MAX_PROVIDER_ID_LENGTH);
        modelId = requireText(modelId, "modelId", MAX_MODEL_ID_LENGTH);
    }

    /**
     * 校验文本参数非空且去除首尾空白，校验失败时使用字段名称构造稳定异常。
     *
     * @param value 待校验文本
     * @param field 字段名称
     * @param maximumLength 持久化协议允许的最大长度
     * @return 去除首尾空白后的文本
     */
    private static String requireText(String value, String field, int maximumLength) {
        Objects.requireNonNull(value, field + " must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        if (normalized.length() > maximumLength) {
            throw new IllegalArgumentException(field + " length must not exceed " + maximumLength);
        }
        return normalized;
    }
}
