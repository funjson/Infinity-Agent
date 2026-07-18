
package dev.infinityagent.workspace.context;

import java.util.List;
import java.util.Objects;

/**
 * 保存两个仓库上下文快照之间的可解释分区差异。
 *
 * @param previousRevision 旧工作区版本
 * @param currentRevision 新工作区版本
 * @param changes 有序变化列表
 * @param truncated 是否因差异条目预算而截断
 */
public record RepositoryContextDiff(
        String previousRevision,
        String currentRevision,
        List<ContextChange> changes,
        boolean truncated
) {
    /**
     * 校验前后版本并复制不可变差异列表。
     */
    public RepositoryContextDiff {
        previousRevision = Objects.requireNonNull(previousRevision, "previousRevision 不能为空");
        currentRevision = requireText(currentRevision, "currentRevision");
        changes = List.copyOf(Objects.requireNonNull(changes, "changes 不能为空"));
    }

    /**
     * 判断两个快照在分区级别是否完全一致。
     *
     * @return 没有差异时返回 {@code true}
     */
    public boolean isEmpty() {
        return changes.isEmpty();
    }

    /**
     * 校验文本参数非空并返回规范化结果。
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
