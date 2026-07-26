package dev.infinityagent.controlplane.skills;

import dev.infinityagent.skills.tool.SkillToolCodec;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Objects;

/**
 * 使用 Jackson 3 严格解析 read_skill 参数。
 */
public final class JacksonSkillToolCodec implements SkillToolCodec {
    private final JsonMapper jsonMapper;

    /** 创建 Skill 工具参数解码器。 */
    public JacksonSkillToolCodec(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
    }

    /** 只接受一个非空 name 字段。 */
    @Override
    public String decodeName(String argumentsJson) {
        try {
            JsonNode root = jsonMapper.readTree(argumentsJson);
            if (root == null || !root.isObject() || root.size() != 1
                    || root.get("name") == null || !root.get("name").isString()
                    || root.get("name").stringValue().isBlank()) {
                throw new IllegalArgumentException("read_skill 只接受非空 name 字段");
            }
            return root.get("name").stringValue().strip();
        } catch (JacksonException failure) {
            throw new IllegalArgumentException("read_skill 参数不是合法 JSON", failure);
        }
    }
}
