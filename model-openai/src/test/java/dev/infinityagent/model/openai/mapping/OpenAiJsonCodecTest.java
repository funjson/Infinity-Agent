package dev.infinityagent.model.openai.mapping;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OpenAiJsonCodecTest {
    @Test
    void 同一工具结构可以转换为两种协议参数() {
        OpenAiJsonCodec codec = new OpenAiJsonCodec(JsonMapper.builder().build());
        String schema = """
                {"type":"object","properties":{"path":{"type":"string"}},
                 "required":["path"],"additionalProperties":false}
                """;

        assertDoesNotThrow(() -> codec.toResponsesParameters(schema));
        assertDoesNotThrow(() -> codec.toChatParameters(schema));
    }

    @Test
    void 非对象结构会被拒绝() {
        OpenAiJsonCodec codec = new OpenAiJsonCodec(JsonMapper.builder().build());
        assertThrows(IllegalArgumentException.class, () -> codec.toChatParameters("[]"));
    }
}
