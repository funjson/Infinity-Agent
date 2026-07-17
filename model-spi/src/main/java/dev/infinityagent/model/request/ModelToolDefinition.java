package dev.infinityagent.model.request;

import java.util.Objects;

/**
 * 描述本次采样向模型公开的工具名称、说明和参数结构。
 */
public record ModelToolDefinition(
        String name,
        String description,
        String inputSchemaJson
) {
    /**
     * 校验模型可见工具的名称、说明和参数结构原文。
     */
    public ModelToolDefinition {
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(description, "description must not be null");
        Objects.requireNonNull(inputSchemaJson, "inputSchemaJson must not be null");
    }
}
