package dev.infinityagent.controlplane.config;

import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.protocol.ModelProtocol;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证生产控制面只接受显式启用的真实模型供应商配置。
 *
 * <p>测试只创建网关对象，不发送网络请求，也不读取开发机 API Key。</p>
 */
final class ModelGatewayConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ModelGatewayConfiguration.class)
            .withBean(JsonMapper.class, () -> JsonMapper.builder().build());

    /**
     * 没有显式启用供应商时，控制面必须拒绝使用测试模型静默启动。
     */
    @Test
    void rejectsConfigurationWithoutEnabledProvider() {
        contextRunner.run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseMessage("至少需要显式启用一个真实模型供应商");
        });
    }

    /**
     * 显式配置 Chat Completions 兼容供应商后，应创建统一模型路由且不访问网络。
     */
    @Test
    void createsGatewayForExplicitProvider() {
        contextRunner
                .withPropertyValues(
                        "infinity.agent.models.providers.deepseek.enabled=true",
                        "infinity.agent.models.providers.deepseek.protocol=OPENAI_CHAT_COMPLETIONS",
                        "infinity.agent.models.providers.deepseek.base-url=https://example.invalid/v1",
                        "infinity.agent.models.providers.deepseek.api-key=test-value-not-used",
                        "infinity.agent.models.providers.deepseek.timeout=1s",
                        "infinity.agent.models.providers.deepseek.models[0].model-id=test-model",
                        "infinity.agent.models.providers.deepseek.models[0].base-instructions=测试可信基础指令"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ModelGateway.class);
                });
    }

    /**
     * 启用模型却没有提供基础指令时，控制面必须在创建网关阶段失败关闭。
     *
     * <p>该门禁防止 Runtime 在缺少可信指令层时静默退化为仅使用仓库内容或用户输入。</p>
     */
    @Test
    void rejectsEnabledModelWithoutBaseInstructions() {
        contextRunner
                .withPropertyValues(
                        "infinity.agent.models.providers.deepseek.enabled=true",
                        "infinity.agent.models.providers.deepseek.protocol=OPENAI_CHAT_COMPLETIONS",
                        "infinity.agent.models.providers.deepseek.base-url=https://example.invalid/v1",
                        "infinity.agent.models.providers.deepseek.api-key=test-value-not-used",
                        "infinity.agent.models.providers.deepseek.models[0].model-id=test-model"
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseMessage("baseInstructions 不能为空");
                });
    }

    /**
     * Spring 配置对象进入调试或异常文本时不得暴露 API Key。
     */
    @Test
    void providerPropertiesToString对凭证脱敏() {
        InfinityModelProperties.ProviderProperties properties =
                new InfinityModelProperties.ProviderProperties(
                        true,
                        ModelProtocol.OPENAI_RESPONSES,
                        "https://example.invalid/v1",
                        "sensitive-api-key",
                        Duration.ofSeconds(30),
                        true,
                        null,
                        List.of()
                );

        assertThat(properties.toString())
                .doesNotContain("sensitive-api-key")
                .doesNotContain("example.invalid")
                .contains("apiKey=***");
    }

    /**
     * 模型配置进入调试文本时不得暴露可信基础指令正文。
     */
    @Test
    void modelPropertiesToString对基础指令脱敏() {
        InfinityModelProperties.ModelProperties properties =
                new InfinityModelProperties.ModelProperties(
                        "test-model",
                        "sensitive-base-instructions",
                        true,
                        false,
                        false,
                        false
                );

        assertThat(properties.toString())
                .doesNotContain("sensitive-base-instructions")
                .contains("baseInstructions=***");
    }
}
