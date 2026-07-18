package dev.infinityagent.runtime.step;

import java.util.List;
import java.util.Objects;

/**
 * 描述两次模型采样之间需要重新告知模型的世界状态变化。
 *
 * @param previousHash 上一次已持久化快照指纹；首步为空字符串
 * @param currentHash 当前快照指纹
 * @param initial 是否为首个模型可见快照
 * @param changedSectionIds 发生变化或首次出现的分区标识
 * @param modelContext 仅包含变化分区的模型可见文本
 */
public record WorldStateDiff(
        String previousHash,
        String currentHash,
        boolean initial,
        List<String> changedSectionIds,
        String modelContext
) {
    /**
     * 校验指纹、变化分区和模型上下文，并复制为不可变集合。
     */
    public WorldStateDiff {
        previousHash = Objects.requireNonNull(previousHash, "previousHash 不能为空");
        currentHash = requireText(currentHash, "currentHash");
        changedSectionIds = List.copyOf(Objects.requireNonNull(
                changedSectionIds,
                "changedSectionIds 不能为空"
        ));
        modelContext = Objects.requireNonNull(modelContext, "modelContext 不能为空");
    }

    /**
     * 判断当前快照是否无需向模型补充任何世界状态内容。
     *
     * @return 无变化时返回 {@code true}
     */
    public boolean isEmpty() {
        return changedSectionIds.isEmpty();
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
