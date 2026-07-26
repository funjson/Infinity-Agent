package dev.infinityagent.controlplane.memory;

import dev.infinityagent.memory.model.MemoryDocument;
import dev.infinityagent.memory.tool.MemoryToolArgumentCodec;
import dev.infinityagent.memory.tool.ReadMemoryArguments;
import dev.infinityagent.memory.tool.SearchMemoryArguments;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 使用 Jackson 3 严格实现 search_memory 和 read_memory 参数协议。
 */
public final class JacksonMemoryToolArgumentCodec implements MemoryToolArgumentCodec {
    private final JsonMapper jsonMapper;

    /** 创建记忆工具编解码器。 */
    public JacksonMemoryToolArgumentCodec(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
    }

    /** 严格解析搜索参数并拒绝未知字段。 */
    @Override
    public SearchMemoryArguments decodeSearch(String argumentsJson) {
        JsonNode root = objectRoot(argumentsJson);
        requireOnlyFields(root, Set.of("query", "limit"));
        JsonNode limit = root.get("limit");
        return new SearchMemoryArguments(
                requiredText(root, "query"),
                limit == null ? 5 : limit.intValue()
        );
    }

    /** 严格解析 UUID 记忆标识。 */
    @Override
    public ReadMemoryArguments decodeRead(String argumentsJson) {
        JsonNode root = objectRoot(argumentsJson);
        requireOnlyFields(root, Set.of("memoryId"));
        return new ReadMemoryArguments(UUID.fromString(requiredText(root, "memoryId")));
    }

    /** 编码只包含路由字段的搜索结果。 */
    @Override
    public String encodeSearchResult(List<MemoryDocument> documents) {
        return write(documents.stream().map(document -> {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("memory_id", document.memoryId());
            value.put("title", document.title());
            value.put("summary", document.summary());
            value.put("status", document.status().name());
            value.put("revision", document.revision());
            return value;
        }).toList());
    }

    /** 编码完整记忆正文、来源和时效状态。 */
    @Override
    public String encodeDocument(MemoryDocument document) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("memory_id", document.memoryId());
        value.put("title", document.title());
        value.put("summary", document.summary());
        value.put("detail", document.detail());
        value.put("source_citations", document.sourceCitations());
        value.put("status", document.status().name());
        value.put("revision", document.revision());
        value.put("updated_at", document.updatedAt());
        value.put("verification_required", document.status().name().equals("STALE"));
        return write(value);
    }

    /** 解析 JSON 对象根节点。 */
    private JsonNode objectRoot(String json) {
        try {
            JsonNode root = jsonMapper.readTree(json);
            if (root == null || !root.isObject()) {
                throw new IllegalArgumentException("工具参数必须是 JSON 对象");
            }
            return root;
        } catch (JacksonException failure) {
            throw new IllegalArgumentException("工具参数不是合法 JSON", failure);
        }
    }

    /** 拒绝未声明字段。 */
    private static void requireOnlyFields(JsonNode root, Set<String> allowed) {
        root.propertyNames().forEach(name -> {
            if (!allowed.contains(name)) {
                throw new IllegalArgumentException("工具参数包含未知字段：" + name);
            }
        });
    }

    /** 读取必填字符串。 */
    private static String requiredText(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isString() || value.stringValue().isBlank()) {
            throw new IllegalArgumentException(field + " 必须是非空字符串");
        }
        return value.stringValue().strip();
    }

    /** 编码模型可见 JSON。 */
    private String write(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException failure) {
            throw new IllegalStateException("无法编码记忆工具结果", failure);
        }
    }
}
