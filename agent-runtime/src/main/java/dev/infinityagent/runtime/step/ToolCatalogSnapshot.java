package dev.infinityagent.runtime.step;

import dev.infinityagent.runtime.support.Hashing;
import dev.infinityagent.model.request.ModelToolDefinition;
import dev.infinityagent.tool.AgentTool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 固定一次采样中工具定义与真实执行器之间的一致视图。
 */
public final class ToolCatalogSnapshot {
    private final Map<String, AgentTool> tools;
    private final Set<String> exposedNames;
    private final List<ModelToolDefinition> modelDefinitions;
    private final String hash;
    /**
     * 复制工具映射、校验名称唯一性，并生成模型定义与执行器共同使用的稳定目录哈希。
     */
    public ToolCatalogSnapshot(Map<String, AgentTool> tools) {
        this(tools, tools.keySet());
    }

    /**
     * 固定全部执行器和本次允许向模型公开的名称集合。
     *
     * <p>执行映射必须包含延迟工具，保证激活后能够执行；模型定义只包含 DIRECT 与
     * 当前 Thread 已激活工具。HIDDEN 名称不能出现在 exposedNames。</p>
     */
    public ToolCatalogSnapshot(Map<String, AgentTool> tools, Set<String> exposedNames) {
        Objects.requireNonNull(tools, "tools 不能为空");
        Objects.requireNonNull(exposedNames, "exposedNames 不能为空");
        this.tools = Map.copyOf(new LinkedHashMap<>(tools));
        this.exposedNames = Set.copyOf(exposedNames);
        this.modelDefinitions = this.tools.values().stream()
                .filter(tool -> this.exposedNames.contains(tool.definition().name()))
                .map(tool -> new ModelToolDefinition(
                        tool.definition().name(),
                        tool.definition().description(),
                        tool.definition().inputSchemaJson()
                ))
                .toList();
        String definitions = this.tools.values().stream()
                .map(tool -> tool.definition())
                .map(definition -> String.join("\u001f",
                        definition.name(),
                        definition.description(),
                        definition.inputSchemaJson(),
                        definition.sideEffect().name(),
                        definition.defaultRisk().name(),
                        definition.parallelism().name(),
                        definition.idempotency().name(),
                        definition.timeout().toString()
                ))
                .sorted()
                .reduce("", (left, right) -> left + "\n" + right);
        String exposure = this.exposedNames.stream().sorted().reduce(
                "",
                (left, right) -> left + "\nexposed=" + right
        );
        this.hash = Hashing.sha256(definitions + exposure);
    }
    /**
     * 按名称或标识查询对象。
     */
    public Optional<AgentTool> find(String name) {
        // 模型只能执行本次采样明确公开的工具。仅把定义从 Prompt 中隐藏并不构成
        // 安全边界；否则模型猜中 DEFERRED/HIDDEN 名称仍可绕过渐进目录。
        return exposedNames.contains(name)
                ? Optional.ofNullable(tools.get(name))
                : Optional.empty();
    }
    /**
     * 返回当前快照向模型公开的工具定义。
     */
    public List<ModelToolDefinition> modelDefinitions() {
        return modelDefinitions;
    }
    /**
     * 返回当前快照的稳定内容指纹。
     */
    public String hash() {
        return hash;
    }
    /**
     * 返回当前快照包含的元素数量。
     */
    public int size() {
        return tools.size();
    }
}
