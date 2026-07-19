package dev.infinityagent.controlplane;

import dev.infinityagent.controlplane.config.InfinityWorkspaceProperties;
import dev.infinityagent.workspace.config.WorkspaceLimits;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 验证 Spring Boot 4 能从正式 application.yml 绑定工作区安全预算。
 */
final class InfinityWorkspacePropertiesTest {

    /**
     * 文件输出、定位扫描和行数必须是 limits 的同级配置，避免 YAML 缩进使安全预算失效。
     */
    @Test
    void bindsIndependentFileOutputAndScanBudgets() throws Exception {
        StandardEnvironment environment = new StandardEnvironment();
        var sources = new YamlPropertySourceLoader().load(
                "application",
                new ClassPathResource("application.yml")
        );
        environment.getPropertySources().addFirst(sources.getFirst());

        InfinityWorkspaceProperties properties = Binder.get(environment)
                .bind("infinity.agent.workspace", InfinityWorkspaceProperties.class)
                .orElseThrow(() -> new AssertionError("工作区配置未能从 application.yml 绑定"));
        WorkspaceLimits limits = properties.toLimits();

        assertEquals(65_536, limits.maxFileReadBytes());
        assertEquals(16_777_216L, limits.maxFileScanBytes());
        assertEquals(400, limits.maxFileReadLines());
    }
}
