package dev.infinityagent.appserver.transport;

import dev.infinityagent.appserver.server.AppServerConnection;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;

import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 在当前进程标准输入输出上运行一个 App Server 连接。
 *
 * <p>stdout 只能承载 JSONL 协议；应用日志必须写入 stderr 或文件。EOF、shutdown 通知或输入
 * 超限都会关闭连接并返回调用方，由 Spring 生命周期继续释放 Runtime 资源。</p>
 */
public final class StdioAppServer implements AutoCloseable {
    public static final int MAXIMUM_INPUT_CHARACTERS = 1_048_576;
    public static final int OUTPUT_QUEUE_CAPACITY = 1_024;

    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(StdioAppServer.class);

    private final BoundedLineReader input;
    private final AppServerConnection connection;
    private final AtomicBoolean closed = new AtomicBoolean();

    /** 使用当前进程 UTF-8 标准流创建服务器。 */
    public StdioAppServer(AppServerConnectionFactory connectionFactory) {
        Objects.requireNonNull(connectionFactory, "connectionFactory 不能为空");
        this.input = new BoundedLineReader(
                // 直接绑定进程标准文件描述符，避免把协议传输误写成业务标准输出日志。
                new BufferedReader(
                        new InputStreamReader(new FileInputStream(FileDescriptor.in),
                                StandardCharsets.UTF_8),
                        8_192
                ),
                MAXIMUM_INPUT_CHARACTERS
        );
        JsonLineWriter output = new JsonLineWriter(
                new OutputStreamWriter(new FileOutputStream(FileDescriptor.out),
                        StandardCharsets.UTF_8),
                OUTPUT_QUEUE_CAPACITY
        );
        this.connection = connectionFactory.create(output);
    }

    /** 阻塞处理输入行，直到客户端关闭管道或请求 shutdown。 */
    public void serve() throws IOException {
        try {
            while (!closed.get() && !connection.shutdownRequested()) {
                String line = input.readLine();
                if (line == null) {
                    break;
                }
                connection.handleLine(line);
            }
        } finally {
            close();
        }
    }

    /** 返回当前连接，供 Outbox 和模型增量观察器投递事件。 */
    public AppServerConnection connection() {
        return connection;
    }

    /** 关闭输入、连接及其单写线程。 */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        connection.close();
        try {
            input.close();
        } catch (IOException closeFailure) {
            LOGGER.error(
                    "infinity.agent.app_server.input_close_failed",
                    AgentLogContext.empty(),
                    closeFailure
            );
        }
    }

    /**
     * 创建与具体标准输出 Writer 绑定的连接。
     */
    @FunctionalInterface
    public interface AppServerConnectionFactory {
        /** 创建连接。 */
        AppServerConnection create(JsonLineWriter output);
    }
}
