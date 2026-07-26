package dev.infinityagent.controlplane.stream;

import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.store.AgentStateStore;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 把持久化 Agent Item 投影为支持 Last-Event-ID 的 HTTP SSE 事件流。
 *
 * <p>Codex App Server 公开实现使用 JSON-RPC 通知；HTTP SSE、MySQL 游标和每连接轮询是
 * Infinity 控制面适配。该服务只发送已经脱敏的 Agent Item，不暴露 canonical Rollout、
 * Transcript 正文或模型 delta。断线后客户端使用最后确认的 Item sequence 继续读取。</p>
 */
public final class DurableEventStreamService implements ThreadEventSignal, AutoCloseable {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(
            DurableEventStreamService.class
    );
    private static final int PAGE_SIZE = 200;
    private static final Duration POLL_INTERVAL = Duration.ofMillis(500);
    private static final Duration KEEP_ALIVE_INTERVAL = Duration.ofSeconds(15);
    private static final long EMITTER_TIMEOUT_MILLIS = Duration.ofMinutes(30).toMillis();

    private final AgentStateStore stateStore;
    private final ExecutorService streams = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentHashMap<UUID, Object> threadSignals = new ConcurrentHashMap<>();

    /**
     * 创建持久化事件流服务。
     *
     * @param stateStore Agent Item 事实来源
     */
    public DurableEventStreamService(AgentStateStore stateStore) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
    }

    /**
     * 从排他游标之后打开一个先回放、后持续轮询的 SSE 流。
     *
     * @param threadId Thread 标识
     * @param afterExclusive Last-Event-ID；首次连接为零
     * @return 已启动异步发送的 SSE emitter
     */
    public SseEmitter open(UUID threadId, long afterExclusive) {
        Objects.requireNonNull(threadId, "threadId must not be null");
        if (afterExclusive < 0) {
            throw new IllegalArgumentException("Last-Event-ID must not be negative");
        }
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MILLIS);
        AtomicBoolean closed = new AtomicBoolean();
        emitter.onCompletion(() -> closed.set(true));
        emitter.onTimeout(() -> closed.set(true));
        emitter.onError(failure -> closed.set(true));
        streams.submit(() -> pump(threadId, afterExclusive, emitter, closed));
        return emitter;
    }

    /**
     * 通知本 JVM 中等待该 Thread 新事件的连接立即检查持久化游标。
     *
     * <p>通知只是延迟优化，不是事实来源；跨 JVM 或通知丢失时，连接仍会按轮询间隔
     * 查询数据库，因此不会漏掉已经提交的终态事件。</p>
     *
     * @param threadId 已有新持久化 Item 的 Thread
     */
    @Override
    public void signal(UUID threadId) {
        Object monitor = threadSignals.computeIfAbsent(
                Objects.requireNonNull(threadId, "threadId must not be null"),
                ignored -> new Object()
        );
        synchronized (monitor) {
            monitor.notifyAll();
        }
    }

    /**
     * 按数据库 sequence 持续发送事件；每次查询都覆盖连接建立后的并发提交窗口。
     */
    private void pump(
            UUID threadId,
            long initialCursor,
            SseEmitter emitter,
            AtomicBoolean closed
    ) {
        long cursor = initialCursor;
        Instant lastWrite = Instant.now();
        try {
            while (!closed.get()) {
                List<AgentItem> page = stateStore.listItemsAfter(threadId, cursor, PAGE_SIZE);
                if (!page.isEmpty()) {
                    for (AgentItem item : page) {
                        send(emitter, item);
                        cursor = item.sequence();
                    }
                    lastWrite = Instant.now();
                    continue;
                }
                if (Duration.between(lastWrite, Instant.now()).compareTo(KEEP_ALIVE_INTERVAL) >= 0) {
                    emitter.send(SseEmitter.event().comment("keepalive"));
                    lastWrite = Instant.now();
                }
                awaitSignal(threadId);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            completeQuietly(emitter);
        } catch (IOException disconnected) {
            // 客户端断线是正常生命周期。正文和网络异常消息都不进入日志。
            LOGGER.info(
                    "infinity.agent.event_stream.disconnected",
                    AgentLogContext.thread(threadId),
                    "lastSequence=" + cursor
            );
            completeQuietly(emitter);
        } catch (RuntimeException failure) {
            LOGGER.error(
                    "infinity.agent.event_stream.failed",
                    AgentLogContext.thread(threadId),
                    failure
            );
            emitter.completeWithError(failure);
        }
    }

    /** 发送一条已经脱敏的持久化 Item。 */
    private static void send(SseEmitter emitter, AgentItem item) throws IOException {
        emitter.send(SseEmitter.event()
                .id(Long.toString(item.sequence()))
                .name(item.type().name())
                .data(item));
    }

    /** 等待本地 Outbox 通知或轮询超时。 */
    private void awaitSignal(UUID threadId) throws InterruptedException {
        Object monitor = threadSignals.computeIfAbsent(threadId, ignored -> new Object());
        synchronized (monitor) {
            monitor.wait(POLL_INTERVAL.toMillis());
        }
    }

    /** 在连接已关闭时幂等完成 emitter。 */
    private static void completeQuietly(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (RuntimeException ignored) {
            // Spring 可能已经由断线回调完成 emitter；重复完成不改变持久化游标语义。
        }
    }

    /** 关闭全部活动 SSE 虚拟线程。 */
    @Override
    public void close() {
        streams.close();
    }
}
