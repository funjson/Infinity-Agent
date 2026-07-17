package dev.infinityagent.runtime.step;

/**
 * 定义每次采样向模型公开的工具目录来源。
 */
@FunctionalInterface
public interface ToolCatalogProvider {
    /**
     * 捕获当前调用所需的不可变快照。
     */
    ToolCatalogSnapshot capture(TurnContextSnapshot turnContext, WorldStateSnapshot worldState);
}
