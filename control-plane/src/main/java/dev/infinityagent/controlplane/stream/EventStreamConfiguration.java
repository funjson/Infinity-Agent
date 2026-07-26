package dev.infinityagent.controlplane.stream;

import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.store.mysql.repository.MySqlEventOutboxStore;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 注册基于持久化 Item 游标的 SSE 服务。
 */
@Configuration(proxyBeanMethods = false)
public class EventStreamConfiguration {
    /**
     * 创建并由 Spring 生命周期关闭持久化事件流服务。
     *
     * @param stateStore Agent Item 存储
     * @return SSE 事件服务
     */
    @Bean(destroyMethod = "close")
    DurableEventStreamService durableEventStreamService(AgentStateStore stateStore) {
        return new DurableEventStreamService(stateStore);
    }

    /**
     * 创建把事务 Outbox 投递到本地客户端事件通道的后台监视器。
     *
     * @param outboxStore MySQL Outbox 存储
     * @param eventSignals SSE 与 App Server 唤醒通道
     * @param clock 统一时钟
     * @return 可随 Spring 容器关闭的 Outbox 分发器
     */
    @Bean(destroyMethod = "close")
    OutboxDeliveryMonitor outboxDeliveryMonitor(
            MySqlEventOutboxStore outboxStore,
            java.util.List<ThreadEventSignal> eventSignals,
            Clock clock
    ) {
        return new OutboxDeliveryMonitor(outboxStore, eventSignals, clock);
    }
}
