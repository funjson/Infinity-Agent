package dev.infinityagent.runtime.api;

import org.junit.jupiter.api.Test;

/**
 * 将 Runtime 与 Context Harness 的场景验收纳入 Maven Surefire 生命周期。
 *
 * <p>原有验收入口保留场景编排与可读输出，本类只负责让任一断言失败都能使
 * {@code mvn verify} 失败，避免“手工运行通过”与工程门禁脱节。</p>
 */
final class RuntimeHarnessAcceptanceTest {

    /**
     * 执行 Runtime 的模型、工具、调度、中断与恢复场景。
     *
     * @throws Exception 场景执行或并发等待失败时向 Surefire 传播
     */
    @Test
    void runtimeScenariosMustPass() throws Exception {
        RuntimeAcceptanceMain.main(new String[0]);
    }

    /**
     * 执行世界状态差异和步骤快照场景。
     */
    @Test
    void contextHarnessScenariosMustPass() {
        ContextHarnessAcceptanceMain.main(new String[0]);
    }
}
