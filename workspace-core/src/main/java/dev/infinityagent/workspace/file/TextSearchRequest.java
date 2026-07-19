package dev.infinityagent.workspace.file;

import java.util.Objects;

/**
 * 描述一次工作区文本搜索的路径、RE2 匹配方式、表达式长度和结果限制。
 */
public record TextSearchRequest(
        String query,
        String path,
        boolean caseSensitive,
        boolean regularExpression,
        int maxResults
) {
    private static final int MAX_QUERY_CHARACTERS = 1_024;

    /**
     * 校验搜索文本和结果上限，并为空路径提供当前工作目录默认值。
     */
    public TextSearchRequest {
        Objects.requireNonNull(query, "query 不能为空");
        query = query.trim();
        if (query.isEmpty()) {
            throw new IllegalArgumentException("query 不能为空白");
        }
        if (query.length() > MAX_QUERY_CHARACTERS) {
            throw new IllegalArgumentException("query 长度不能超过 " + MAX_QUERY_CHARACTERS + " 个字符");
        }
        path = path == null || path.isBlank() ? "." : path.trim();
        if (maxResults < 1) {
            throw new IllegalArgumentException("maxResults 必须为正数");
        }
    }
}
