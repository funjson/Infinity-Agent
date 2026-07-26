package dev.infinityagent.runtime.tool;

import dev.infinityagent.runtime.step.ToolCatalogProvider;
import dev.infinityagent.runtime.step.ToolCatalogSnapshot;
import dev.infinityagent.runtime.step.TurnContextSnapshot;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.catalog.AgentToolSource;
import dev.infinityagent.tool.catalog.ToolExposure;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 注册工具并生成模型公开与 Runtime 执行共用的目录快照。
 */
public final class ToolRegistry implements ToolCatalogProvider {
    private final Map<String, AgentTool> tools;
    private final ToolActivationStore activationStore;
    private final ToolCatalogState catalogState;
    /**
     * 注册工具、拒绝重名定义，并生成模型展示与 Runtime 执行共用的稳定目录。
     */
    public ToolRegistry(Collection<? extends AgentTool> tools) {
        this(
                tools,
                List.of(),
                new InMemoryToolActivationStore(),
                new ToolCatalogState()
        );
    }

    /**
     * 注册内置与外部来源工具，并固定执行目录和暴露策略。
     */
    public ToolRegistry(
            Collection<? extends AgentTool> tools,
            Collection<? extends AgentToolSource> sources,
            ToolActivationStore activationStore,
            ToolCatalogState catalogState
    ) {
        Objects.requireNonNull(tools, "tools must not be null");
        Objects.requireNonNull(sources, "sources 不能为空");
        this.activationStore = Objects.requireNonNull(
                activationStore,
                "activationStore 不能为空"
        );
        this.catalogState = Objects.requireNonNull(catalogState, "catalogState 不能为空");
        Map<String, AgentTool> byName = new LinkedHashMap<>();
        List<AgentTool> discovered = new java.util.ArrayList<>(tools);
        for (AgentToolSource source : sources) {
            discovered.addAll(source.loadTools());
        }
        discovered.stream()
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
        this.catalogState.replace(this.tools);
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
        return snapshot(
                activationStore.listActivated(turnContext.threadId()),
                turnContext.taskKind()
        );
    }

    /**
     * 恢复未完成 Step 时排除由该 Step 自身首次产生的延迟工具激活。
     */
    @Override
    public ToolCatalogSnapshot captureForRestore(
            TurnContextSnapshot turnContext,
            WorldStateSnapshot worldState,
            java.util.UUID restoringStepId
    ) {
        Objects.requireNonNull(turnContext, "turnContext 不能为空");
        Objects.requireNonNull(worldState, "worldState 不能为空");
        Objects.requireNonNull(restoringStepId, "restoringStepId 不能为空");
        return snapshot(
                activationStore.listActivatedExcept(
                        turnContext.threadId(),
                        restoringStepId
                ),
                turnContext.taskKind()
        );
    }

    /**
     * 根据已激活名称构建包含完整执行器、但只公开直接与已激活工具的目录。
     */
    private ToolCatalogSnapshot snapshot(
            Set<String> activated,
            dev.infinityagent.domain.task.TaskKind taskKind
    ) {
        Set<String> exposed = new LinkedHashSet<>();
        for (AgentTool tool : tools.values()) {
            ToolExposure exposure = tool.catalogMetadata().exposure();
            boolean reviewTask =
                    taskKind == dev.infinityagent.domain.task.TaskKind.REVIEW;
            boolean readOnly = tool.definition().sideEffect()
                    == dev.infinityagent.tool.definition.ToolSideEffect.READ_ONLY;
            String namespace = tool.catalogMetadata().namespace();
            boolean collaborationTool = "collaboration".equals(namespace);
            boolean remoteMcpTool = namespace.startsWith("mcp:");
            // Codex ReviewTask 明确关闭 Web Search 和协作能力。Infinity 还保守排除远端 MCP，
            // 因为单一 sideEffect 字段无法证明 READ_ONLY MCP 不需要网络或外部凭证。
            boolean reviewEligible = !reviewTask
                    || readOnly && !collaborationTool && !remoteMcpTool;
            if (reviewEligible && (exposure == ToolExposure.DIRECT
                    || exposure == ToolExposure.DEFERRED
                    && activated.contains(tool.definition().name()))) {
                exposed.add(tool.definition().name());
            }
        }
        return new ToolCatalogSnapshot(tools, exposed);
    }
}
