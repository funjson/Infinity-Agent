package dev.infinityagent.controlplane.mcp;

import dev.infinityagent.mcp.McpJsonCodec;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 使用 Jackson 3 实现 MCP 参数和结果 JSON 边界。
 */
public final class JacksonMcpJsonCodec implements McpJsonCodec {
    private final JsonMapper jsonMapper;

    /** 创建 MCP JSON 编解码器。 */
    public JacksonMcpJsonCodec(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
    }

    /** 严格要求模型参数根节点为对象并转换为 Map。 */
    @Override
    public Map<String, Object> decodeArguments(String argumentsJson) {
        try {
            JsonNode root = jsonMapper.readTree(argumentsJson);
            if (root == null || !root.isObject()) {
                throw new IllegalArgumentException("MCP 工具参数必须是 JSON 对象");
            }
            Map<?, ?> raw = jsonMapper.convertValue(root, Map.class);
            LinkedHashMap<String, Object> result = new LinkedHashMap<>();
            raw.forEach((key, value) -> result.put(String.valueOf(key), value));
            return Map.copyOf(result);
        } catch (JacksonException failure) {
            throw new IllegalArgumentException("MCP 工具参数不是合法 JSON", failure);
        }
    }

    /** 把 MCP Schema 或结果对象编码为 JSON。 */
    @Override
    public String encode(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException failure) {
            throw new IllegalStateException("无法编码 MCP 数据", failure);
        }
    }
}
