package dev.infinityagent.store.mysql.config;

import dev.infinityagent.goal.plan.PlanStore;
import dev.infinityagent.goal.store.GoalStore;
import dev.infinityagent.memory.spi.MemoryStore;
import dev.infinityagent.rollout.history.ThreadRollbackStore;
import dev.infinityagent.rollout.store.RolloutStore;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.tool.ToolActivationStore;
import dev.infinityagent.collaboration.CollaborationStore;
import dev.infinityagent.governance.GovernanceStore;
import dev.infinityagent.store.mysql.repository.MySqlApprovalStore;
import dev.infinityagent.store.mysql.repository.MySqlAgentStateStore;
import dev.infinityagent.store.mysql.repository.MySqlEventOutboxStore;
import dev.infinityagent.store.mysql.repository.MySqlGoalStore;
import dev.infinityagent.store.mysql.repository.MySqlMemoryStore;
import dev.infinityagent.store.mysql.repository.MySqlPlanStore;
import dev.infinityagent.store.mysql.repository.MySqlRolloutStore;
import dev.infinityagent.store.mysql.repository.MySqlThreadRollbackStore;
import dev.infinityagent.store.mysql.repository.MySqlToolActivationStore;
import dev.infinityagent.store.mysql.repository.MySqlCollaborationStore;
import dev.infinityagent.store.mysql.repository.MySqlGovernanceStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 注册基于 Spring JDBC 事务的 MySQL 状态存储实现。
 */
@Configuration(proxyBeanMethods = false)
public class MySqlStoreConfiguration {

    /**
     * 创建基于 Spring JDBC 事务的 MySQL Agent 状态存储。
     *
     * @param jdbcTemplate JDBC 操作模板
     * @param transactionManager Spring 事务管理器
     * @return Agent 状态存储
     */
    @Bean
    AgentStateStore agentStateStore(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        return new MySqlAgentStateStore(jdbcTemplate, new TransactionTemplate(transactionManager));
    }

    /**
     * 创建 canonical Rollout 的 MySQL 追加与 Replay 存储。
     *
     * @param jdbcTemplate JDBC 操作模板
     * @param transactionManager Spring 事务管理器
     * @return Rollout 存储端口
     */
    @Bean
    RolloutStore rolloutStore(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        return new MySqlRolloutStore(jdbcTemplate, new TransactionTemplate(transactionManager));
    }

    /**
     * 创建 Agent Item Outbox 的认领与确认存储。
     *
     * @param jdbcTemplate JDBC 操作模板
     * @param transactionManager Spring 事务管理器
     * @return MySQL Outbox 存储
     */
    @Bean
    MySqlEventOutboxStore eventOutboxStore(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        return new MySqlEventOutboxStore(
                jdbcTemplate,
                new TransactionTemplate(transactionManager)
        );
    }

    /**
     * 创建 Tool Approval 请求与决定的 MySQL 原子存储。
     */
    @Bean
    MySqlApprovalStore approvalStore(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        return new MySqlApprovalStore(
                jdbcTemplate,
                new TransactionTemplate(transactionManager)
        );
    }

    /**
     * 创建追加回滚标记并同步更新模型可见投影的 MySQL 存储。
     */
    @Bean
    ThreadRollbackStore threadRollbackStore(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        return new MySqlThreadRollbackStore(
                jdbcTemplate,
                new TransactionTemplate(transactionManager)
        );
    }

    /**
     * 创建将 Goal 当前投影与 canonical Rollout 同事务提交的 MySQL Store。
     *
     * @param jdbcTemplate JDBC 操作模板
     * @param transactionManager Spring 事务管理器
     * @return Goal 持久化端口
     */
    @Bean
    GoalStore goalStore(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        return new MySqlGoalStore(
                jdbcTemplate,
                new TransactionTemplate(transactionManager)
        );
    }

    /**
     * 创建将 update_plan 完整快照与 canonical Rollout 同事务提交的 MySQL Store。
     *
     * @param jdbcTemplate JDBC 操作模板
     * @param transactionManager Spring 事务管理器
     * @return Plan 持久化端口
     */
    @Bean
    PlanStore planStore(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        return new MySqlPlanStore(
                jdbcTemplate,
                new TransactionTemplate(transactionManager)
        );
    }

    /**
     * 创建带阶段一候选租约和阶段二全局租约的长期记忆存储。
     *
     * @param jdbcTemplate JDBC 操作模板
     * @param transactionManager Spring 事务管理器
     * @return 长期记忆持久化端口
     */
    @Bean
    MemoryStore memoryStore(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        return new MySqlMemoryStore(
                jdbcTemplate,
                new TransactionTemplate(transactionManager)
        );
    }

    /**
     * 创建 Thread 级延迟工具激活存储。
     *
     * @param jdbcTemplate JDBC 操作模板
     * @param transactionManager Spring 事务管理器
     * @return 工具激活存储
     */
    @Bean
    ToolActivationStore toolActivationStore(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        return new MySqlToolActivationStore(
                jdbcTemplate,
                new TransactionTemplate(transactionManager)
        );
    }

    /**
     * 创建跨节点共享的子代理树、执行许可和 Mailbox 存储。
     */
    @Bean
    CollaborationStore collaborationStore(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        return new MySqlCollaborationStore(
                jdbcTemplate,
                new TransactionTemplate(transactionManager)
        );
    }

    /**
     * 创建租户配额、成本、审计和模型发布治理存储。
     */
    @Bean
    GovernanceStore governanceStore(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            JsonMapper jsonMapper
    ) {
        return new MySqlGovernanceStore(
                jdbcTemplate,
                new TransactionTemplate(transactionManager),
                jsonMapper
        );
    }
}
