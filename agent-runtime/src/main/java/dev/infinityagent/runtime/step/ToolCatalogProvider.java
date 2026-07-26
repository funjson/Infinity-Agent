package dev.infinityagent.runtime.step;

import java.util.UUID;

/**
 * 定义每次采样向模型公开的工具目录来源。
 */
@FunctionalInterface
public interface ToolCatalogProvider {
    /**
     * 捕获当前调用所需的不可变快照。
     */
    ToolCatalogSnapshot capture(TurnContextSnapshot turnContext, WorldStateSnapshot worldState);

    /**
     * 恢复未完成 Step 时捕获与原采样一致的工具目录。
     *
     * <p>默认实现适用于目录不会被工具调用动态改变的 Provider。支持延迟工具激活的
     * Provider 必须排除由当前未完成 Step 自己产生的激活记录，否则一次成功的
     * {@code tool_search} 会被误判为工具目录漂移，进而阻断其幂等恢复。</p>
     *
     * @param turnContext 固定的 Turn 上下文
     * @param worldState 当前重新捕获的世界状态
     * @param restoringStepId 正在恢复的 Step 标识
     * @return 与该 Step 原始采样语义一致的工具目录
     */
    default ToolCatalogSnapshot captureForRestore(
            TurnContextSnapshot turnContext,
            WorldStateSnapshot worldState,
            UUID restoringStepId
    ) {
        return capture(turnContext, worldState);
    }
}
