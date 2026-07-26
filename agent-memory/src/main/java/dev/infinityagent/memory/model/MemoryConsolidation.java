package dev.infinityagent.memory.model;

import java.util.List;
import java.util.Objects;

/**
 * 保存一次全局串行整合生成的路由摘要和活动文档集合。
 *
 * @param summary 面向模型的紧凑记忆路由索引
 * @param documents 整合后的活动或时效化文档
 */
public record MemoryConsolidation(String summary, List<MemoryDocument> documents) {
    /** 校验全局整合结果。 */
    public MemoryConsolidation {
        summary = Objects.requireNonNull(summary, "summary 不能为空").strip();
        documents = List.copyOf(Objects.requireNonNull(documents, "documents 不能为空"));
    }
}
