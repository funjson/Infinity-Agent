package dev.infinityagent.tools.execution.support;

import dev.infinityagent.execution.model.ExecutionKind;
import dev.infinityagent.execution.sandbox.SandboxProfile;

/**
 * 由可信应用配置为工具选择不可提升的 Sandbox Profile。
 */
@FunctionalInterface
public interface SandboxProfileResolver {
    /**
     * 解析指定执行类型的沙箱配置。
     *
     * @param kind 执行类型
     * @return 可信沙箱配置
     */
    SandboxProfile resolve(ExecutionKind kind);
}
