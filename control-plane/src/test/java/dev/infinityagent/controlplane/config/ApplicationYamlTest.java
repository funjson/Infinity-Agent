package dev.infinityagent.controlplane.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证生产 {@code application.yml} 能被 Spring Boot 解析，并保持关键配置层级。
 */
final class ApplicationYamlTest {

    /**
     * 解析实际配置文件并检查 Runtime、供应商和工作区限制的扁平键。
     *
     * @throws Exception YAML 语法或资源读取失败时使构建失败
     */
    @Test
    void productionConfigurationHasExpectedHierarchy() throws Exception {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<PropertySource<?>> sources = loader.load(
                "infinity-agent-application",
                new ClassPathResource("application.yml")
        );

        assertThat(sources).hasSize(1);
        PropertySource<?> source = sources.getFirst();
        assertThat(source.containsProperty("infinity.agent.runtime.recovery-scan-interval")).isTrue();
        assertThat(source.containsProperty("infinity.agent.models.providers.deepseek.protocol")).isTrue();
        assertThat(source.containsProperty(
                "infinity.agent.models.providers.deepseek.models[0].base-instructions"
        )).isTrue();
        assertThat(source.containsProperty("infinity.agent.workspace.instruction-fallback-file-names")).isTrue();
        assertThat(source.containsProperty("infinity.agent.workspace.limits.max-file-read-bytes")).isTrue();
        assertThat(source.containsProperty("infinity.agent.workspace.limits.git-command-timeout")).isTrue();
        assertThat(source.containsProperty(
                "infinity.agent.execution.sandbox-profiles.workspace-write.run-as-user-id"
        )).isTrue();
        assertThat(source.containsProperty(
                "infinity.agent.execution.sandbox-profiles.workspace-write.maximum-input-bytes"
        )).isTrue();
    }
}
