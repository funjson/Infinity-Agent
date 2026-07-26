package dev.infinityagent.controlplane.stream;

import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.store.mysql.repository.MySqlEventOutboxStore;
import dev.infinityagent.store.mysql.repository.OutboxEvent;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 把事务 Outbox 至少一次投递到本 JVM 的客户端事件唤醒通道。
 *
 * <p>客户端仍从数据库按游标读取 Item，因此重复通知安全；先通知后崩溃会由超时认领
 * 重试，先提交后尚未通知也会由 SSE 定时轮询补齐。MySQL Outbox 是 Infinity 多 JVM
 * 工程适配，不描述成 Codex App Server 的原生事件传输。</p>
 */
public final class OutboxDeliveryMonitor implements AutoCloseable {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(
            OutboxDeliveryMonitor.class
    );
    private static final int BATCH_SIZE = 100;
    private static final Duration CLAIM_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(1);

    private final MySqlEventOutboxStore outboxStore;
    private final List<ThreadEventSignal> eventSignals;
    private final Clock clock;
    private final String owner = "outbox-" + UUID.randomUUID();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("infinity-agent-outbox-", 0).factory()
    );
    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * 创建并启动 Outbox 分发器。
     *
     * @param outboxStore Outbox 认领端口
     * @param eventSignals 本地 SSE 与 App Server 唤醒通道
     * @param clock 统一时钟
     */
    public OutboxDeliveryMonitor(
            MySqlEventOutboxStore outboxStore,
            List<ThreadEventSignal> eventSignals,
            Clock clock
    ) {
        this.outboxStore = Objects.requireNonNull(outboxStore, "outboxStore must not be null");
        this.eventSignals = List.copyOf(Objects.requireNonNull(
                eventSignals,
                "eventSignals must not be null"
        ));
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        executor.scheduleWithFixedDelay(this::deliverSafely, 0, 250, TimeUnit.MILLISECONDS);
    }

    /** 捕获单轮基础设施异常，防止 ScheduledExecutor 永久停止后续分发。 */
    private void deliverSafely() {
        if (closed.get()) {
            return;
        }
        try {
            deliverBatch();
        } catch (RuntimeException failure) {
            LOGGER.error(
                    "infinity.agent.outbox.batch_failed",
                    AgentLogContext.empty(),
                    failure
            );
        }
    }

    /** 认领并逐条至少一次投递一个有界批次。 */
    private void deliverBatch() {
        List<OutboxEvent> events = outboxStore.claim(
                owner,
                BATCH_SIZE,
                clock.instant(),
                CLAIM_TIMEOUT
        );
        for (OutboxEvent event : events) {
            try {
                RuntimeException firstFailure = null;
                // 一个慢客户端不能阻止同 JVM 的其他客户端通道收到唤醒。任一通道失败时仍保留
                // Outbox 重试；所有通道都按持久化游标读取，因此重试产生的重复唤醒是安全的。
                for (ThreadEventSignal eventSignal : eventSignals) {
                    try {
                        eventSignal.signal(event.threadId());
                    } catch (RuntimeException signalFailure) {
                        if (firstFailure == null) {
                            firstFailure = signalFailure;
                        } else {
                            firstFailure.addSuppressed(signalFailure);
                        }
                    }
                }
                if (firstFailure != null) {
                    throw new IllegalStateException("客户端事件通道唤醒失败", firstFailure);
                }
                outboxStore.markPublished(event.eventId(), owner, clock.instant());
            } catch (RuntimeException failure) {
                outboxStore.releaseForRetry(
                        event.eventId(),
                        owner,
                        clock.instant().plus(RETRY_DELAY)
                );
                LOGGER.error(
                        "infinity.agent.outbox.delivery_failed",
                        AgentLogContext.thread(event.threadId()),
                        failure
                );
            }
        }
    }

    /** 停止继续认领 Outbox 记录。 */
    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            executor.shutdownNow();
        }
    }
}
