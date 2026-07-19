package dev.infinityagent.controlplane.bootstrap;

import dev.infinityagent.runtime.api.AgentRuntime;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ApplicationArguments;

import java.time.Duration;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证控制面恢复监视器的启动扫描和幂等启动语义。
 */
class RuntimeRecoveryMonitorTest {

    /**
     * ApplicationRunner 被重复调用时只能启动一次扫描循环。
     */
    @Test
    void 启动恢复扫描只执行一次() {
        AgentRuntime runtime = mock(AgentRuntime.class);
        when(runtime.recoverAbandonedTasks()).thenReturn(List.of());
        ApplicationArguments arguments = mock(ApplicationArguments.class);

        try (RuntimeRecoveryMonitor monitor = new RuntimeRecoveryMonitor(
                runtime,
                Duration.ofHours(1)
        )) {
            monitor.run(arguments);
            monitor.run(arguments);
        }

        verify(runtime, times(1)).recoverAbandonedTasks();
    }
}
