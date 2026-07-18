
package dev.infinityagent.workspace.context;

import java.util.Objects;

/**
 * 保存一个稳定仓库上下文分区的比较状态和模型可见文本。
 *
 * @param sectionId 稳定分区标识
 * @param comparisonState 用于判断变化的规范化状态
 * @param modelContext 当前分区需要注入模型的文本
 * @param hash 分区内容指纹
 */
public record RepositoryContextSection(
        String sectionId,
        String comparisonState,
        String modelContext,
        String hash
) {
    /**
     * 校验分区标识、比较状态、模型文本和指纹。
     */
    public RepositoryContextSection {
        sectionId = requireText(sectionId, "sectionId");
        comparisonState = Objects.requireNonNull(comparisonState, "comparisonState 不能为空");
        modelContext = Objects.requireNonNull(modelContext, "modelContext 不能为空");
        hash = requireText(hash, "hash");
    }

    /**
     * 根据分区内容计算稳定指纹并创建上下文分区。
     *
     * @param sectionId 稳定分区标识
     * @param comparisonState 规范化比较状态
     * @param modelContext 模型可见文本
     * @return 仓库上下文分区
     */
    public static RepositoryContextSection create(
            String sectionId,
            String comparisonState,
            String modelContext
    ) {
        String normalizedId = requireText(sectionId, "sectionId");
        String comparison = Objects.requireNonNull(comparisonState, "comparisonState 不能为空");
        String context = Objects.requireNonNull(modelContext, "modelContext 不能为空");
        return new RepositoryContextSection(
                normalizedId,
                comparison,
                context,
                WorkspaceHashing.sha256(normalizedId + "\n" + comparison + "\n" + context)
        );
    }

    /**
     * 校验文本参数非空并返回去除首尾空白后的值。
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
