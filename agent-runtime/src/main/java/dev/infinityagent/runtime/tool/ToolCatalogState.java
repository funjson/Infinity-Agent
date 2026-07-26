package dev.infinityagent.runtime.tool;

import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.catalog.ToolCatalogMetadata;
import dev.infinityagent.tool.catalog.ToolExposure;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 保存工具执行器与渐进检索元数据的当前节点快照。
 */
public final class ToolCatalogState {
    private volatile Map<String, AgentTool> tools = Map.of();

    /** 由 ToolRegistry 原子替换当前节点工具快照。 */
    public void replace(Map<String, AgentTool> current) {
        this.tools = Map.copyOf(new LinkedHashMap<>(
                Objects.requireNonNull(current, "current 不能为空")
        ));
    }

    /** 返回当前节点所有执行器快照。 */
    public Map<String, AgentTool> tools() {
        return tools;
    }

    /**
     * 使用名称、说明、命名空间和关键词进行稳定、可解释的延迟工具检索。
     */
    public List<AgentTool> search(String query, int limit) {
        String normalized = Objects.requireNonNull(query, "query 不能为空")
                .strip()
                .toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || limit < 1) {
            throw new IllegalArgumentException("query 不能为空且 limit 必须为正数");
        }
        List<ScoredTool> matches = new ArrayList<>();
        for (AgentTool tool : tools.values()) {
            ToolCatalogMetadata metadata = tool.catalogMetadata();
            if (metadata.exposure() != ToolExposure.DEFERRED) {
                continue;
            }
            int score = score(tool, metadata, normalized);
            if (score > 0) {
                matches.add(new ScoredTool(tool, score));
            }
        }
        return matches.stream()
                .sorted(Comparator.comparingInt(ScoredTool::score).reversed()
                        .thenComparing(value -> value.tool().definition().name()))
                .limit(limit)
                .map(ScoredTool::tool)
                .toList();
    }

    /** 计算一个延迟工具的可解释文本匹配分数。 */
    private static int score(
            AgentTool tool,
            ToolCatalogMetadata metadata,
            String query
    ) {
        String name = tool.definition().name().toLowerCase(Locale.ROOT);
        String description = tool.definition().description().toLowerCase(Locale.ROOT);
        int score = name.equals(query) ? 100 : name.contains(query) ? 50 : 0;
        if (description.contains(query)) {
            score += 20;
        }
        if (metadata.namespace().toLowerCase(Locale.ROOT).contains(query)) {
            score += 10;
        }
        for (String keyword : metadata.keywords()) {
            if (keyword.toLowerCase(Locale.ROOT).contains(query)
                    || query.contains(keyword.toLowerCase(Locale.ROOT))) {
                score += 15;
            }
        }
        return score;
    }

    /** 保存工具与匹配分数。 */
    private record ScoredTool(AgentTool tool, int score) {
        /** 校验匹配结果。 */
        private ScoredTool {
            Objects.requireNonNull(tool, "tool 不能为空");
        }
    }
}
