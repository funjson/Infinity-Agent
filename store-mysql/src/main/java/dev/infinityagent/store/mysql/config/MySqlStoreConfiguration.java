package dev.infinityagent.store.mysql.config;

import dev.infinityagent.store.mysql.repository.MySqlAgentStateStore;
import dev.infinityagent.runtime.store.AgentStateStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
}
