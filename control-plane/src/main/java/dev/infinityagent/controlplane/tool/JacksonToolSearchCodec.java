package dev.infinityagent.controlplane.tool;

import dev.infinityagent.runtime.tool.ToolSearchCodec;
import dev.infinityagent.runtime.tool.ToolSearchQuery;
import dev.infinityagent.tool.AgentTool;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 使用 Jackson 3 严格实现 tool_search 参数与紧凑结果协议。
 */
public final class JacksonToolSearchCodec implements ToolSearchCodec {
    private final JsonMapper jsonMapper;

    /** 创建工具搜索 JSON 编解码器。 */
    public JacksonToolSearchCodec(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
    }

    /** 严格解析 query 和可选 limit。 */
    @Override
    public ToolSearchQuery decode(String argumentsJson) {
        try {
            JsonNode root = jsonMapper.readTree(argumentsJson);
            if (root == null || !root.isObject()) {
                throw new IllegalArgumentException("tool_search 参数必须是 JSON 对象");
            }
            root.propertyNames().forEach(name -> {
                if (!Set.of("query", "limit").contains(name)) {
                    throw new IllegalArgumentException("tool_search 包含未知字段：" + name);
                }
            });
            JsonNode query = root.get("query");
            if (query == null || !query.isString()) {
                throw new IllegalArgumentException("query 必须是字符串");
            }
            JsonNode limit = root.get("limit");
            return new ToolSearchQuery(
                    query.stringValue(),
                    limit == null ? 5 : limit.intValue()
            );
        } catch (JacksonException failure) {
            throw new IllegalArgumentException("tool_search 参数不是合法 JSON", failure);
        }
    }

    /** 编码名称、说明和命名空间，不在搜索结果中复制完整 Schema。 */
    @Override
    public String encode(List<AgentTool> tools) {
        List<Map<String, Object>> values = tools.stream().map(tool -> {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("name", tool.definition().name());
            value.put("description", tool.definition().description());
            value.put("namespace", tool.catalogMetadata().namespace());
            value.put("available_next_step", true);
            return value;
        }).toList();
        try {
            return jsonMapper.writeValueAsString(values);
        } catch (JacksonException failure) {
            throw new IllegalStateException("无法编码 tool_search 结果", failure);
        }
    }
}
