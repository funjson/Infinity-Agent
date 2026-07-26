package dev.infinityagent.appserver.transport;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 使用一个专用线程把完整 JSON 行写入输出流。
 *
 * <p>模型增量和请求响应可能来自不同线程。统一单写线程可防止两段 JSON 交错，同时固定容量
 * 队列防止客户端停止读取后占满宿主机内存。</p>
 */
public final class JsonLineWriter implements AutoCloseable {
    private static final Object STOP = new Object();
    private static final Duration RELIABLE_OFFER_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(2);

    private final BufferedWriter writer;
    private final ArrayBlockingQueue<Object> queue;
    private final Thread worker;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();

    /** 创建并立即启动单写线程。 */
    public JsonLineWriter(Writer writer, int capacity) {
        this.writer = new BufferedWriter(Objects.requireNonNull(writer, "writer 不能为空"));
        if (capacity < 8) {
            throw new IllegalArgumentException("capacity 不能小于 8");
        }
        this.queue = new ArrayBlockingQueue<>(capacity);
        this.worker = Thread.ofPlatform()
                .daemon(true)
                .name("infinity-app-server-writer")
                .unstarted(this::writeLoop);
        this.worker.start();
    }

    /**
     * 可靠排队响应或持久化通知。
     *
     * <p>若慢客户端在限定时间内仍未释放容量，连接必须失败并由客户端按游标重连，不能无限等待
     * Runtime 线程或丢弃权威事件。</p>
     */
    public void sendReliable(String line) {
        requireOpen();
        try {
            if (!queue.offer(requireLine(line), RELIABLE_OFFER_TIMEOUT.toMillis(),
                    TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("App Server 输出队列已饱和");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("发送 App Server 消息时被中断", interrupted);
        }
    }

    /**
     * 尝试排队可丢弃的模型增量。
     *
     * @return 成功进入队列时返回 {@code true}
     */
    public boolean sendBestEffort(String line) {
        if (closed.get() || failure.get() != null) {
            return false;
        }
        return queue.offer(requireLine(line));
    }

    /** 串行写入完整行并在每条消息后刷新，确保交互请求不会滞留在缓冲区。 */
    private void writeLoop() {
        try {
            while (true) {
                Object value = queue.take();
                if (value == STOP) {
                    break;
                }
                writer.write((String) value);
                writer.newLine();
                writer.flush();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException outputFailure) {
            failure.compareAndSet(null, outputFailure);
        }
    }

    /** 在接受新消息前检查连接和写线程状态。 */
    private void requireOpen() {
        if (closed.get()) {
            throw new IllegalStateException("App Server 输出已经关闭");
        }
        Throwable outputFailure = failure.get();
        if (outputFailure != null) {
            throw new IllegalStateException("App Server 输出流写入失败", outputFailure);
        }
    }

    /** 拒绝包含换行的非完整 JSONL 消息。 */
    private static String requireLine(String line) {
        Objects.requireNonNull(line, "line 不能为空");
        if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("JSONL 消息不能包含物理换行");
        }
        return line;
    }

    /** 停止写线程并刷新输出；标准输出由进程生命周期负责最终关闭。 */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        // 关闭时不再保证尚未发送的 delta；优先给停止标记腾出容量，避免线程永久存活。
        if (!queue.offer(STOP)) {
            queue.clear();
            queue.offer(STOP);
        }
        try {
            worker.join(CLOSE_WAIT.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (worker.isAlive()) {
            worker.interrupt();
        }
        try {
            writer.flush();
        } catch (IOException ignored) {
            // 输出端已经断开时刷新失败不改变连接终止语义。
        }
    }
}
