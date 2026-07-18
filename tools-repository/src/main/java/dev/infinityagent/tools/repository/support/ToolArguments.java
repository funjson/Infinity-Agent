package dev.infinityagent.tools.repository.support;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Objects;

/**
 * 解析模型生成的工具参数，并把类型错误转换为稳定中文说明。
 */
public final class ToolArguments {
    private final JsonNode root;

    /**
     * 解析并校验工具参数根节点必须是 JSON 对象。
     *
     * @param jsonMapper Jackson 3 映射器
     * @param argumentsJson 模型生成的参数原文
     */
    public ToolArguments(JsonMapper jsonMapper, String argumentsJson) {
        Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
        Objects.requireNonNull(argumentsJson, "argumentsJson 不能为空");
        try {
            this.root = jsonMapper.readTree(argumentsJson);
        } catch (JacksonException invalidJson) {
            throw new IllegalArgumentException("工具参数必须是合法 JSON", invalidJson);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("工具参数根节点必须是 JSON 对象");
        }
    }

    /**
     * 读取必填字符串字段。
     *
     * @param name 字段名称
     * @return 非空字符串
     */
    public String requiredString(String name) {
        JsonNode value = root.get(name);
        if (value == null || !value.isString() || value.stringValue().isBlank()) {
            throw new IllegalArgumentException(name + " 必须是非空字符串");
        }
        return value.stringValue();
    }

    /**
     * 读取可选字符串字段，不存在时返回默认值。
     *
     * @param name 字段名称
     * @param defaultValue 默认值
     * @return 字符串字段值
     */
    public String string(String name, String defaultValue) {
        JsonNode value = root.get(name);
        if (value == null || value.isNull()) {
            return defaultValue;
        }
        if (!value.isString()) {
            throw new IllegalArgumentException(name + " 必须是字符串");
        }
        return value.stringValue();
    }

    /**
     * 读取可选整数，不存在时返回默认值。
     *
     * @param name 字段名称
     * @param defaultValue 默认值
     * @return 整数字段值
     */
    public int integer(String name, int defaultValue) {
        JsonNode value = root.get(name);
        if (value == null || value.isNull()) {
            return defaultValue;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new IllegalArgumentException(name + " 必须是整数");
        }
        return value.intValue();
    }

    /**
     * 读取可选布尔字段，不存在时返回默认值。
     *
     * @param name 字段名称
     * @param defaultValue 默认值
     * @return 布尔字段值
     */
    public boolean bool(String name, boolean defaultValue) {
        JsonNode value = root.get(name);
        if (value == null || value.isNull()) {
            return defaultValue;
        }
        if (!value.isBoolean()) {
            throw new IllegalArgumentException(name + " 必须是布尔值");
        }
        return value.booleanValue();
    }
}
