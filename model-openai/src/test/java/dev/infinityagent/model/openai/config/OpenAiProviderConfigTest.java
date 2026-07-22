package dev.infinityagent.model.openai.config;

import dev.infinityagent.model.protocol.ModelProtocol;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
                Duration.ofSeconds(30)
        );

        assertFalse(config.toString().contains("secret-value"));
        assertFalse(config.toString().contains("api.openai.com"));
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
                Duration.ofSeconds(30)
        ));
    }

    /**
     * Provider 路由指纹必须感知端点和超时漂移，但不得包含凭证。
     */
    @Test
    void 路由指纹感知调用语义且不泄露凭证() {
        OpenAiProviderConfig first = new OpenAiProviderConfig(
                "openai",
                ModelProtocol.OPENAI_RESPONSES,
                "https://first.example/v1",
                "first-secret",
                Duration.ofSeconds(30)
        );
        OpenAiProviderConfig changedEndpoint = new OpenAiProviderConfig(
                "openai",
                ModelProtocol.OPENAI_RESPONSES,
                "https://second.example/v1",
                "second-secret",
                Duration.ofSeconds(30)
        );
        OpenAiProviderConfig changedCredentialOnly = new OpenAiProviderConfig(
                "openai",
                ModelProtocol.OPENAI_RESPONSES,
                "https://first.example/v1/",
                "rotated-secret",
                Duration.ofSeconds(30)
        );
        OpenAiProviderConfig changedStreaming = new OpenAiProviderConfig(
                "openai",
                ModelProtocol.OPENAI_RESPONSES,
                "https://first.example/v1/",
                "first-secret",
                Duration.ofSeconds(30),
                true
        );

        assertNotEquals(first.routeFingerprint(), changedEndpoint.routeFingerprint());
        assertNotEquals(first.routeFingerprint(), changedStreaming.routeFingerprint());
        assertTrue(first.routeFingerprint().equals(changedCredentialOnly.routeFingerprint()));
        assertFalse(first.routeFingerprint().contains("first-secret"));
    }

    /** 验证 Chat 流式 Usage 扩展开关属于需要冻结的线协议语义。 */
    @Test
    void chatUsage扩展变化会改变WireProfile指纹() {
        ChatWireProfile compatible = ChatWireProfile.compatibleDefault();
        ChatWireProfile withUsage = new ChatWireProfile(
                compatible.instructionRole(),
                compatible.tokenLimitField(),
                compatible.parallelToolCallsParameter(),
                compatible.strictToolSchemaParameter(),
                compatible.reasoningContentReplay(),
                true
        );

        assertNotEquals(compatible.fingerprintSource(), withUsage.fingerprintSource());
    }
}
