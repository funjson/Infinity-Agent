package dev.infinityagent.controlplane.appserver;

import dev.infinityagent.appserver.server.AppServerConnection;
import dev.infinityagent.appserver.spi.AppServerBackend;
import dev.infinityagent.appserver.transport.StdioAppServer;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Objects;

/**
 * 在 Spring 容器完成装配后运行阻塞式 stdio App Server。
 *
 * <p>该组件不创建额外读取线程。主启动线程负责协议读取，Runtime 自己的调度器负责长任务；
 * EOF 或 shutdown 后关闭 Spring 容器，统一释放定时器、数据库连接池和工具执行器。</p>
 */
public final class AppServerRuntime implements ApplicationRunner, AutoCloseable {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(AppServerRuntime.class);

    private final JsonMapper jsonMapper;
    private final AppServerBackend backend;
    private final AppServerEventBridge eventBridge;
    private final ConfigurableApplicationContext applicationContext;
    private final String serverVersion;
    private volatile StdioAppServer server;

    /** 创建 App Server 运行入口。 */
    public AppServerRuntime(
            JsonMapper jsonMapper,
            AppServerBackend backend,
            AppServerEventBridge eventBridge,
            ConfigurableApplicationContext applicationContext,
            String serverVersion
    ) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
        this.backend = Objects.requireNonNull(backend, "backend 不能为空");
        this.eventBridge = Objects.requireNonNull(eventBridge, "eventBridge 不能为空");
        this.applicationContext = Objects.requireNonNull(
                applicationContext,
                "applicationContext 不能为空"
        );
        this.serverVersion = Objects.requireNonNull(serverVersion, "serverVersion 不能为空");
    }

    /** 启动单连接 stdio 服务并在连接结束后关闭整个应用。 */
    @Override
    public void run(ApplicationArguments args) {
        StdioAppServer created = new StdioAppServer(output -> new AppServerConnection(
                jsonMapper,
                output,
                backend,
                serverVersion
        ));
        server = created;
        eventBridge.attach(created.connection());
        LOGGER.info(
                "infinity.agent.app_server.started",
                AgentLogContext.empty(),
                "transport=stdio"
        );
        try {
            created.serve();
        } catch (IOException transportFailure) {
            LOGGER.error(
                    "infinity.agent.app_server.transport_failed",
                    AgentLogContext.empty(),
                    transportFailure
            );
        } finally {
            eventBridge.detach(created.connection());
            // 客户端管道关闭意味着本地 Host 生命周期结束；关闭容器才能释放所有非守护资源。
            applicationContext.close();
        }
    }

    /** 由 Spring 关闭阶段终止 stdio 连接。 */
    @Override
    public void close() {
        StdioAppServer current = server;
        if (current != null) {
            current.close();
        }
    }
}
