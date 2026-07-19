package dev.infinityagent.workspace;

import org.junit.jupiter.api.Test;

/**
 * 将工作区、项目指令、Git 读取和上下文场景纳入 Maven Surefire 生命周期。
 */
final class WorkspacePhase4AcceptanceTest {

    /**
     * 执行阶段四工作区场景，任何断言或资源清理失败都必须使构建失败。
     *
     * @throws Exception 场景准备、Git 调用或资源清理失败时向 Surefire 传播
     */
    @Test
    void workspaceScenariosMustPass() throws Exception {
        WorkspacePhase4AcceptanceMain.main(new String[0]);
    }
}
