package dev.infinityagent.memory.tool;

import java.util.Objects;

/**
 * 保存 search_memory 的严格参数。
 *
 * @param query 搜索文本
 * @param limit 最大结果数
 */
public record SearchMemoryArguments(String query, int limit) {
    /** 校验搜索文本与结果上限。 */
    public SearchMemoryArguments {
        query = Objects.requireNonNull(query, "query 不能为空").strip();
        if (query.isEmpty() || limit < 1 || limit > 20) {
            throw new IllegalArgumentException("query 不能为空且 limit 必须处于 1 到 20");
        }
    }
}
