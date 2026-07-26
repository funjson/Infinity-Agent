package dev.infinityagent.contextsource;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 保存一项不可信外部上下文及其引用、截断和时效信息。
 *
 * @param content 模型可见正文
 * @param citations 来源引用
 * @param truncated 是否因预算截断
 * @param observedAt 查询时间
 */
public record ContextSourceResult(
        String content,
        List<ContextCitation> citations,
        boolean truncated,
        Instant observedAt
) {
    /** 校验正文、引用和观察时间。 */
    public ContextSourceResult {
        content = Objects.requireNonNull(content, "content 不能为空");
        citations = List.copyOf(Objects.requireNonNull(citations, "citations 不能为空"));
        Objects.requireNonNull(observedAt, "observedAt 不能为空");
    }
}
