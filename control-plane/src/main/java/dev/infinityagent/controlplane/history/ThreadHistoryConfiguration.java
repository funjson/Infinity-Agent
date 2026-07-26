package dev.infinityagent.controlplane.history;

import dev.infinityagent.rollout.history.ThreadHistoryService;
import dev.infinityagent.rollout.history.ThreadRollbackStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 注册 Thread canonical history 的应用服务。
 */
@Configuration(proxyBeanMethods = false)
public class ThreadHistoryConfiguration {

    /**
     * 创建只负责追加回滚事实的历史服务。
     *
     * @param rollbackStore 由基础设施提供的原子回滚端口
     * @return 与 Web 和 MySQL 类型解耦的历史服务
     */
    @Bean
    ThreadHistoryService threadHistoryService(ThreadRollbackStore rollbackStore) {
        return new ThreadHistoryService(rollbackStore);
    }
}
