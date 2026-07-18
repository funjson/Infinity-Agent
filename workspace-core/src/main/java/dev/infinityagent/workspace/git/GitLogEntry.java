
package dev.infinityagent.workspace.git;

import java.time.Instant;
import java.util.Objects;

/**
 * 保存一个最近 Git 提交的公开元数据。
 *
 * @param commitId 完整提交标识
 * @param authorName 作者名称
 * @param authoredAt 作者时间
 * @param subject 提交主题
 */
public record GitLogEntry(
        String commitId,
        String authorName,
        Instant authoredAt,
        String subject
) {
    /**
     * 校验提交标识、作者、时间和主题。
     */
    public GitLogEntry {
        commitId = requireText(commitId, "commitId");
        authorName = requireText(authorName, "authorName");
        Objects.requireNonNull(authoredAt, "authoredAt 不能为空");
        subject = requireText(subject, "subject");
    }

    /**
     * 渲染单行 Git 历史。
     *
     * @return 模型可见提交信息
     */
    public String render() {
        return commitId.substring(0, Math.min(12, commitId.length()))
                + "\t" + authoredAt + "\t" + authorName + "\t" + subject;
    }

    /**
     * 校验文本参数非空并返回规范化值。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
