package dev.infinityagent.runtime.tool;

import java.util.Objects;

/**
 * 保存 tool_search 的严格参数。
 *
 * @param query 工具能力查询
 * @param limit 最大返回数
 */
public record ToolSearchQuery(String query, int limit) {
    /** 校验查询和上限。 */
    public ToolSearchQuery {
        query = Objects.requireNonNull(query, "query 不能为空").strip();
        if (query.isEmpty() || limit < 1 || limit > 12) {
            throw new IllegalArgumentException("query 不能为空且 limit 必须处于 1 到 12");
        }
    }
}
