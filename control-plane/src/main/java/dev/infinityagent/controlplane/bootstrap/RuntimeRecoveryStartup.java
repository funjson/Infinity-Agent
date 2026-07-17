package dev.infinityagent.controlplane.bootstrap;

import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.scheduler.TaskHandle;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

import java.util.List;
import java.util.Objects;

/**
 * 在 Spring Boot 启动完成后执行失效租约恢复扫描。
 */
public final class RuntimeRecoveryStartup implements ApplicationRunner {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(RuntimeRecoveryStartup.class);

    private final AgentRuntime runtime;
    /**
     * 创建启动恢复组件，并保存待触发恢复扫描的 Runtime 入口。
     */
    public RuntimeRecoveryStartup(AgentRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime must not be null");
    }
    /**
     * 执行当前生命周期任务。
     */
    @Override
    public void run(ApplicationArguments arguments) {
        List<TaskHandle> recovered = runtime.recoverAbandonedTasks();
        LOGGER.info(
                "infinity.agent.recovery.startup_scan",
                AgentLogContext.empty(),
                "scheduledCount=" + recovered.size()
        );
    }
}
