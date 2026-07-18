package dev.infinityagent.model.openai.config;

import dev.infinityagent.model.protocol.ModelProtocol;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAiProviderConfigTest {
    @Test
    void toString不会泄露访问凭证() {
        OpenAiProviderConfig config = new OpenAiProviderConfig(
                "openai",
                ModelProtocol.OPENAI_RESPONSES,
                "https:" + "/" + "/api.openai.com/v1/",
                "secret-value",
                Duration.ofSeconds(30),
                true
        );

        assertFalse(config.toString().contains("secret-value"));
        assertTrue(config.toString().contains("apiKey=***"));
        assertTrue(config.baseUrl().endsWith("/v1"));
    }

    @Test
    void 不允许把测试协议交给真实模型适配器() {
        assertThrows(IllegalArgumentException.class, () -> new OpenAiProviderConfig(
                "fake",
                ModelProtocol.FAKE,
                "http:" + "/" + "/localhost",
                "token",
                Duration.ofSeconds(30),
                false
        ));
    }
}
