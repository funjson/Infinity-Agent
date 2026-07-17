package dev.infinityagent.runtime.tool;

import dev.infinityagent.runtime.step.ToolCatalogProvider;
import dev.infinityagent.runtime.step.ToolCatalogSnapshot;
import dev.infinityagent.runtime.step.TurnContextSnapshot;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.tool.AgentTool;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 注册工具并生成模型公开与 Runtime 执行共用的目录快照。
 */
public final class ToolRegistry implements ToolCatalogProvider {
    private final Map<String, AgentTool> tools;
    /**
     * 注册工具、拒绝重名定义，并生成模型展示与 Runtime 执行共用的稳定目录。
     */
    public ToolRegistry(Collection<? extends AgentTool> tools) {
        Objects.requireNonNull(tools, "tools must not be null");
        Map<String, AgentTool> byName = new LinkedHashMap<>();
        tools.stream()
                .sorted((left, right) -> left.definition().name().compareTo(right.definition().name()))
                .forEach(tool -> {
                    AgentTool previous = byName.put(tool.definition().name(), tool);
                    if (previous != null) {
                        throw new IllegalArgumentException(
                                "Duplicate tool name: " + tool.definition().name()
                        );
                    }
                });
        this.tools = Map.copyOf(byName);
    }
    /**
     * 捕获一次模型采样使用的不可变上下文快照。
     */
    @Override
    public ToolCatalogSnapshot capture(
            TurnContextSnapshot turnContext,
            WorldStateSnapshot worldState
    ) {
        Objects.requireNonNull(turnContext, "turnContext must not be null");
        Objects.requireNonNull(worldState, "worldState must not be null");
        return new ToolCatalogSnapshot(tools);
    }
}
