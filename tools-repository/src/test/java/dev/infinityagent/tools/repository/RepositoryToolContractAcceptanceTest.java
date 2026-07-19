package dev.infinityagent.tools.repository;

import org.junit.jupiter.api.Test;

/**
 * 将六个仓库只读工具的公开契约纳入 Maven Surefire 生命周期。
 */
final class RepositoryToolContractAcceptanceTest {

    /**
     * 验证工具名称、副作用、风险、并行性、幂等性与参数结构。
     *
     * @throws Exception 无法读取工具契约或契约不符合预期时向 Surefire 传播
     */
    @Test
    void repositoryToolContractsMustPass() throws Exception {
        RepositoryToolContractAcceptanceMain.main(new String[0]);
    }
}
