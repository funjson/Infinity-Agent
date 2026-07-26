package dev.infinityagent.tools.execution.support;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 解析执行工具参数，并把畸形 JSON 转换为稳定的模型可见错误。
 */
public final class ExecutionToolArguments {
    private final JsonNode root;

    /**
     * 解析 JSON 并要求根节点为对象。
     *
     * @param jsonMapper Jackson 3 映射器
     * @param json 模型生成的原始参数
     */
    public ExecutionToolArguments(JsonMapper jsonMapper, String json) {
        Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
        Objects.requireNonNull(json, "json 不能为空");
        try {
            root = jsonMapper.readTree(json);
        } catch (JacksonException invalidJson) {
            throw new IllegalArgumentException("工具参数必须是合法 JSON", invalidJson);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("工具参数根节点必须是 JSON 对象");
        }
    }

    /**
     * 读取必填非空字符串。
     *
     * @param name 字段名称
     * @return 字段值
     */
    public String requiredString(String name) {
        JsonNode value = root.get(name);
        if (value == null || !value.isString() || value.stringValue().isBlank()) {
            throw new IllegalArgumentException(name + " 必须是非空字符串");
        }
        return value.stringValue();
    }

    /**
     * 读取可选字符串。
     *
     * @param name 字段名称
     * @param defaultValue 默认值
     * @return 字段值或默认值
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
     * 读取字符串数组。
     *
     * @param name 字段名称
     * @return 不可变字符串列表
     */
    public List<String> stringArray(String name) {
        JsonNode value = root.get(name);
        if (value == null || value.isNull()) {
            return List.of();
        }
        if (!value.isArray()) {
            throw new IllegalArgumentException(name + " 必须是字符串数组");
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : value) {
            if (!item.isString()) {
                throw new IllegalArgumentException(name + " 只能包含字符串");
            }
            values.add(item.stringValue());
        }
        return List.copyOf(values);
    }
}
