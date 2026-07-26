package dev.infinityagent.controlplane.config;

import dev.infinityagent.controlplane.skills.JacksonSkillToolCodec;
import dev.infinityagent.skills.service.SkillCatalog;
import dev.infinityagent.skills.service.SkillDiscovery;
import dev.infinityagent.skills.tool.ReadSkillTool;
import dev.infinityagent.skills.tool.SkillToolCodec;
import dev.infinityagent.tool.AgentTool;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;

/**
 * 组装阶段十 Skill 发现、元数据目录和渐进读取工具。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InfinitySkillProperties.class)
@ConditionalOnProperty(
        prefix = "infinity.agent.skills",
        name = "enabled",
        havingValue = "true"
)
public class SkillConfiguration {

    /** 发现已配置根目录并创建不可变 Skill 目录。 */
    @Bean
    SkillCatalog skillCatalog(InfinitySkillProperties properties) {
        SkillDiscovery discovery = new SkillDiscovery();
        return new SkillCatalog(
                discovery.discover(properties.getRoots().stream()
                        .filter(root -> root != null && !root.isBlank())
                        .map(Path::of)
                        .toList()),
                properties.getMaximumContentBytes()
        );
    }

    /** 创建严格 Skill JSON 参数解码器。 */
    @Bean
    SkillToolCodec skillToolCodec(JsonMapper jsonMapper) {
        return new JacksonSkillToolCodec(jsonMapper);
    }

    /** 注册模型显式选择 Skill 后使用的读取工具。 */
    @Bean
    AgentTool readSkillTool(SkillCatalog catalog, SkillToolCodec codec) {
        return new ReadSkillTool(catalog, codec);
    }
}
