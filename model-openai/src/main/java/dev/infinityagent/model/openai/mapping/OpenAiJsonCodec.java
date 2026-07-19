package dev.infinityagent.model.openai.mapping;

import com.openai.core.JsonValue;
import com.openai.models.FunctionParameters;
import com.openai.models.responses.FunctionTool;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 在 Infinity Agent 的 JSON Schema 原文与 OpenAI SDK 参数对象之间转换。
 */
public final class OpenAiJsonCodec {
    private final JsonMapper jsonMapper;

    /**
     * 使用 Jackson 3 映射器创建 JSON 转换器。
     *
     * @param jsonMapper Jackson 3 映射器
     */
    public OpenAiJsonCodec(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
    }

    /**
     * 把 JSON Schema 原文转换为 Responses API 工具参数对象。
     *
     * @param schemaJson JSON Schema 原文
     * @return Responses 工具参数
     */
    public FunctionTool.Parameters toResponsesParameters(String schemaJson) {
        FunctionTool.Parameters.Builder builder = FunctionTool.Parameters.builder();
        parseObject(schemaJson).forEach(
                (name, value) -> builder.putAdditionalProperty(name, JsonValue.from(value))
        );
        return builder.build();
    }

    /**
     * 把 JSON Schema 原文转换为 Chat Completions 工具参数对象。
     *
     * @param schemaJson JSON Schema 原文
     * @return Chat Completions 工具参数
     */
    public FunctionParameters toChatParameters(String schemaJson) {
        FunctionParameters.Builder builder = FunctionParameters.builder();
        parseObject(schemaJson).forEach(
                (name, value) -> builder.putAdditionalProperty(name, JsonValue.from(value))
        );
        return builder.build();
    }

    /**
     * 把 SDK 的 JSON 值序列化为可持久化原文。
     *
     * @param value SDK JSON 值
     * @return JSON 原文
     */
    public String writeJsonValue(JsonValue value) {
        Objects.requireNonNull(value, "value 不能为空");
        try {
            return jsonMapper.writeValueAsString(value.convert(Object.class));
        } catch (JacksonException invalidJson) {
            throw new IllegalArgumentException("无法序列化供应商状态", invalidJson);
        }
    }

    /**
     * 把持久化 JSON 原文恢复为 SDK JSON 值。
     *
     * @param rawPayload JSON 原文
     * @return SDK JSON 值
     */
    public JsonValue readJsonValue(String rawPayload) {
        Objects.requireNonNull(rawPayload, "rawPayload 不能为空");
        try {
            Object value = jsonMapper.readValue(rawPayload, Object.class);
            return JsonValue.from(value);
        } catch (JacksonException invalidJson) {
            throw new IllegalArgumentException("供应商状态不是合法 JSON", invalidJson);
        }
    }

    /**
     * 把持久化 JSON 原文恢复为指定 SDK 类型。
     *
     * @param rawPayload JSON 原文
     * @param targetType SDK 目标类型
     * @param <T> SDK 类型
     * @return SDK 对象
     */
    public <T> T readSdkValue(String rawPayload, Class<T> targetType) {
        return readJsonValue(rawPayload).convert(targetType);
    }

    /**
     * 解析并校验顶层必须为 JSON 对象的参数结构。
     */
    private Map<String, Object> parseObject(String schemaJson) {
        Objects.requireNonNull(schemaJson, "schemaJson 不能为空");
        try {
            JsonNode root = jsonMapper.readTree(schemaJson);
            if (root == null || !root.isObject()) {
                throw new IllegalArgumentException("工具参数结构必须是 JSON 对象");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> result = (Map<String, Object>) toJavaValue(root);
            return result;
        } catch (JacksonException invalidJson) {
            throw new IllegalArgumentException("工具参数结构不是合法 JSON", invalidJson);
        }
    }

    /**
     * 递归把 Jackson 3 节点转换为 SDK 可序列化的 Java 基础对象。
     */
    private Object toJavaValue(JsonNode node) {
        if (node.isObject()) {
            Map<String, Object> values = new LinkedHashMap<>();
            for (String propertyName : node.propertyNames()) {
                values.put(propertyName, toJavaValue(node.get(propertyName)));
            }
            return values;
        }
        if (node.isArray()) {
            List<Object> values = new ArrayList<>(node.size());
            for (int index = 0; index < node.size(); index++) {
                values.add(toJavaValue(node.get(index)));
            }
            return values;
        }
        if (node.isString()) {
            return node.stringValue();
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isNumber()) {
            return node.numberValue();
        }
        if (node.isNull()) {
            return null;
        }
        throw new IllegalArgumentException("工具参数结构包含不支持的 JSON 节点：" + node.getNodeType());
    }
}
