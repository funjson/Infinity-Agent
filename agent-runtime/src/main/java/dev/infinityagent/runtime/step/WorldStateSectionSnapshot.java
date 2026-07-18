package dev.infinityagent.runtime.step;

import dev.infinityagent.runtime.support.Hashing;

import java.util.Objects;

/**
 * 保存一个稳定世界状态分区的比较数据和模型可见文本。
 *
 * <p>分区标识一旦进入持久化数据就不能随意改名。比较数据只保存判断变化所需的
 * 最小事实，模型文本则保存当前分区需要注入模型的完整说明。</p>
 *
 * @param sectionId 稳定分区标识
 * @param comparisonState 用于比较与恢复的规范化状态
 * @param modelContext 当前分区的模型可见文本
 * @param hash 分区内容指纹
 */
public record WorldStateSectionSnapshot(
        String sectionId,
        String comparisonState,
        String modelContext,
        String hash
) {
    /**
     * 校验分区标识、比较状态、模型文本和内容指纹。
     */
    public WorldStateSectionSnapshot {
        sectionId = requireText(sectionId, "sectionId");
        comparisonState = Objects.requireNonNull(comparisonState, "comparisonState 不能为空");
        modelContext = Objects.requireNonNull(modelContext, "modelContext 不能为空");
        hash = requireText(hash, "hash");
    }

    /**
     * 根据稳定标识、比较状态和模型文本创建带指纹的分区快照。
     *
     * @param sectionId 稳定分区标识
     * @param comparisonState 规范化比较状态
     * @param modelContext 模型可见文本
     * @return 世界状态分区快照
     */
    public static WorldStateSectionSnapshot create(
            String sectionId,
            String comparisonState,
            String modelContext
    ) {
        String canonical = requireText(sectionId, "sectionId")
                + "\n" + Objects.requireNonNull(comparisonState, "comparisonState 不能为空")
                + "\n" + Objects.requireNonNull(modelContext, "modelContext 不能为空");
        return new WorldStateSectionSnapshot(
                sectionId,
                comparisonState,
                modelContext,
                Hashing.sha256(canonical)
        );
    }

    /**
     * 校验文本参数非空并返回去除首尾空白后的值。
     *
     * @param value 待校验文本
     * @param field 字段名称
     * @return 规范化文本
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
