package dev.infinityagent.model.openai.gateway;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.message.UserModelMessage;
import dev.infinityagent.model.openai.client.OpenAiClientFactory;
import dev.infinityagent.model.openai.config.ChatWireProfile;
import dev.infinityagent.model.openai.config.OpenAiProviderConfig;
import dev.infinityagent.model.openai.mapping.OpenAiJsonCodec;
import dev.infinityagent.model.output.ModelTextOutput;
import dev.infinityagent.model.protocol.ModelProtocol;
import dev.infinityagent.model.request.ModelRequest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 通过显式环境开关执行真实 DeepSeek 与 GLM 单轮协议冒烟。
 *
 * <p>测试不会输出请求、响应或凭证。默认构建跳过真实网络；开启后缺少任一必要变量会直接失败，
 * 防止把未执行误报成真实供应商已通过。</p>
 */
class RealProviderSmokeTest {

    /** 使用环境中配置的 DeepSeek 模型完成一次无工具 Chat Completions。 */
    @Test
    void deepSeekSingleTurn() {
        runChatSmoke(
                "deepseek",
                "DEEPSEEK_API_KEY",
                "DEEPSEEK_MODEL",
                "DEEPSEEK_BASE_URL",
                "https://api.deepseek.com"
        );
    }

    /** 使用环境中配置的 GLM 模型完成一次无工具 Chat Completions。 */
    @Test
    void glmSingleTurn() {
        runChatSmoke(
                "glm",
                "GLM_API_KEY",
                "GLM_MODEL",
                "GLM_BASE_URL",
                "https://open.bigmodel.cn/api/paas/v4"
        );
    }

    /** 构造真实供应商网关并校验返回至少一个非空文本项。 */
    private static void runChatSmoke(
            String providerId,
            String apiKeyVariable,
            String modelVariable,
            String baseUrlVariable,
            String defaultBaseUrl
    ) {
        Assumptions.assumeTrue(
                "true".equalsIgnoreCase(System.getenv("RUN_REAL_MODEL_TESTS")),
                "未启用真实模型冒烟"
        );
        String apiKey = requiredEnvironment(apiKeyVariable);
        String modelId = requiredEnvironment(modelVariable);
        String baseUrl = optionalEnvironment(baseUrlVariable, defaultBaseUrl);
        ModelRef modelRef = new ModelRef(providerId, modelId);
        ModelInfo modelInfo = new ModelInfo(
                modelRef,
                ModelProtocol.OPENAI_CHAT_COMPLETIONS,
                new ModelCapabilities(false, false, false, false),
                "仅完成当前协议冒烟请求，不调用工具。",
                ChatWireProfile.compatibleDefault().fingerprintSource(),
                "real-smoke-route"
        );
        OpenAiProviderConfig config = new OpenAiProviderConfig(
                providerId,
                ModelProtocol.OPENAI_CHAT_COMPLETIONS,
                baseUrl,
                apiKey,
                Duration.ofSeconds(60)
        );
        try (OpenAiClientFactory clientFactory = new OpenAiClientFactory()) {
            var gateway = new OpenAiChatCompletionsModelGateway(
                    config,
                    ChatWireProfile.compatibleDefault(),
                    clientFactory,
                    new OpenAiJsonCodec(JsonMapper.builder().build())
            );
            var result = gateway.generate(
                    request(modelInfo),
                    CancellationSignal.NONE
            );
            assertFalse(
                    result.outputs().stream()
                            .filter(ModelTextOutput.class::isInstance)
                            .map(ModelTextOutput.class::cast)
                            .map(ModelTextOutput::text)
                            .allMatch(String::isBlank),
                    "真实供应商未返回文本"
            );
        }
    }

    /** 创建不含工具的最小真实模型请求。 */
    private static ModelRequest request(ModelInfo modelInfo) {
        return new ModelRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                1,
                1,
                "a".repeat(64),
                modelInfo.modelRef(),
                modelInfo,
                modelInfo.baseInstructions(),
                List.of(new UserModelMessage("只回复 pong")),
                List.of(),
                64
        );
    }

    /** 读取启用真实测试后必须存在的环境变量，不在异常中包含变量正文。 */
    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("真实模型冒烟缺少环境变量：" + name);
        }
        return value;
    }

    /** 读取可选基础地址。 */
    private static String optionalEnvironment(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
