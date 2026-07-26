package dev.infinityagent.controlplane.collaboration;

import dev.infinityagent.collaboration.CollaborationToolCodec;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.Objects;

/**
 * 使用 Spring Boot 4 的 Jackson 3 实现协作工具 JSON 编解码。
 */
public final class JacksonCollaborationToolCodec implements CollaborationToolCodec {
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };
    private final JsonMapper jsonMapper;

    /**
     * 创建 JSON 编解码器。
     */
    public JacksonCollaborationToolCodec(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
    }

    /**
     * 解析工具参数对象。
     */
    @Override
    public Map<String, Object> decode(String json) {
        try {
            return jsonMapper.readValue(json, MAP_TYPE);
        } catch (tools.jackson.core.JacksonException failure) {
            throw new IllegalArgumentException("协作工具参数不是合法 JSON 对象", failure);
        }
    }

    /**
     * 编码模型可见工具结果。
     */
    @Override
    public String encode(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (tools.jackson.core.JacksonException failure) {
            throw new IllegalStateException("协作工具结果无法编码", failure);
        }
    }
}
