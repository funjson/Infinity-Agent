package dev.infinityagent.domain.model;

import java.util.Objects;

/**
 * 标识任务使用的模型供应商和模型名称。
 */
public record ModelRef(String providerId, String modelId) {

    /**
     * 校验模型供应商标识和模型标识，并去除首尾空白。
     */
    public ModelRef {
        providerId = requireText(providerId, "providerId");
        modelId = requireText(modelId, "modelId");
    }

    /**
     * 校验文本参数非空且去除首尾空白，校验失败时使用字段名称构造稳定异常。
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
