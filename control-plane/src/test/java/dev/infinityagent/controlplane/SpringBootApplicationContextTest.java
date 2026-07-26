package dev.infinityagent.controlplane;

import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.goal.store.GoalStore;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.store.AgentStateStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 使用 Spring Boot 4 正式入口验证控制面完整应用上下文可以完成装配。
 *
 * <p>测试用状态存储替换数据库端口，并关闭 Flyway，避免默认工程门禁依赖外部 MySQL；
 * 模型供应商使用不可路由地址且不发起请求，因此不会读取开发机 API Key。</p>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.flyway.enabled=false",
                "infinity.agent.models.providers.deepseek.enabled=true",
                "infinity.agent.models.providers.deepseek.protocol=OPENAI_CHAT_COMPLETIONS",
                "infinity.agent.models.providers.deepseek.base-url=https://example.invalid/v1",
                "infinity.agent.models.providers.deepseek.api-key=test-value-not-used",
                "infinity.agent.models.providers.deepseek.timeout=1s",
                "infinity.agent.models.providers.deepseek.models[0].model-id=test-model",
                "infinity.agent.models.providers.deepseek.models[0].base-instructions=测试可信基础指令"
        }
)
final class SpringBootApplicationContextTest {
    /** 使用测试替身隔离数据库外部依赖，其他生产配置保持真实装配。 */
    @MockitoBean
    private AgentStateStore stateStore;

    /** 阻止启动恢复扫描访问外部 MySQL，Goal 领域装配仍使用正式实现。 */
    @MockitoBean
    private GoalStore goalStore;

    /** Spring Boot 创建的完整应用上下文。 */
    @Autowired
    private ApplicationContext applicationContext;

    /**
     * 控制面入口应同时装配模型路由、Agent Runtime 和状态存储端口。
     */
    @Test
    void loadsProductionApplicationContext() {
        assertNotNull(applicationContext.getBean(ModelGateway.class));
        assertNotNull(applicationContext.getBean(AgentRuntime.class));
        assertNotNull(applicationContext.getBean(AgentStateStore.class));
    }
}
