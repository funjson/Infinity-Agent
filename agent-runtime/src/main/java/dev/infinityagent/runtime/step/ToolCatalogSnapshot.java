package dev.infinityagent.runtime.step;

import dev.infinityagent.runtime.support.Hashing;
import dev.infinityagent.model.request.ModelToolDefinition;
import dev.infinityagent.tool.AgentTool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 固定一次采样中工具定义与真实执行器之间的一致视图。
 */
public final class ToolCatalogSnapshot {
    private final Map<String, AgentTool> tools;
    private final List<ModelToolDefinition> modelDefinitions;
    private final String hash;
    /**
     * 复制工具映射、校验名称唯一性，并生成模型定义与执行器共同使用的稳定目录哈希。
     */
    public ToolCatalogSnapshot(Map<String, AgentTool> tools) {
        Objects.requireNonNull(tools, "tools must not be null");
        this.tools = Map.copyOf(new LinkedHashMap<>(tools));
        this.modelDefinitions = this.tools.values().stream()
                .map(tool -> new ModelToolDefinition(
                        tool.definition().name(),
                        tool.definition().description(),
                        tool.definition().inputSchemaJson()
                ))
                .toList();
        String canonical = this.tools.values().stream()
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
        this.hash = Hashing.sha256(canonical);
    }
    /**
     * 按名称或标识查询对象。
     */
    public Optional<AgentTool> find(String name) {
        return Optional.ofNullable(tools.get(name));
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
