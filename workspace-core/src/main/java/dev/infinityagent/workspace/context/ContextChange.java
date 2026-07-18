
package dev.infinityagent.workspace.context;

import java.util.Objects;

/**
 * 描述一个仓库上下文分区的可解释变化。
 *
 * @param sectionId 稳定分区标识
 * @param kind 变化类型
 * @param previousHash 旧指纹；新增时为空字符串
 * @param currentHash 新指纹；删除时为空字符串
 */
public record ContextChange(
        String sectionId,
        ContextChangeKind kind,
        String previousHash,
        String currentHash
) {
    /**
     * 校验变化分区、类型和前后指纹。
     */
    public ContextChange {
        sectionId = requireText(sectionId, "sectionId");
        Objects.requireNonNull(kind, "kind 不能为空");
        previousHash = Objects.requireNonNull(previousHash, "previousHash 不能为空");
        currentHash = Objects.requireNonNull(currentHash, "currentHash 不能为空");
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
