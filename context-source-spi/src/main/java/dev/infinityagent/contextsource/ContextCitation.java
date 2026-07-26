package dev.infinityagent.contextsource;

import java.util.Objects;

/**
 * 保存上下文结果的可追溯来源。
 *
 * @param title 来源标题
 * @param uri 来源 URI 或稳定内部标识
 */
public record ContextCitation(String title, String uri) {
    /** 校验标题和来源标识。 */
    public ContextCitation {
        title = requireText(title, "title");
        uri = requireText(uri, "uri");
    }

    /** 校验普通文本字段。 */
    private static String requireText(String value, String field) {
        String normalized = Objects.requireNonNull(value, field + " 不能为空").strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
