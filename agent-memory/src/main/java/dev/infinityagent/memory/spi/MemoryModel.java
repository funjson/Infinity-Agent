package dev.infinityagent.memory.spi;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.memory.model.MemoryConsolidation;
import dev.infinityagent.memory.model.MemoryDocument;
import dev.infinityagent.memory.model.MemoryExtraction;
import dev.infinityagent.memory.model.MemorySource;

import java.util.List;
import java.util.Optional;

/**
 * 定义阶段一结构化提取和阶段二全局整合的模型边界。
 */
public interface MemoryModel {
    /**
     * 从单个 Rollout 提取可复用记忆；无可复用内容时返回空。
     */
    Optional<MemoryExtraction> extract(
            MemorySource source,
            CancellationSignal cancellationSignal
    );

    /**
     * 把新候选与现有文档全局去重、更新时效并生成路由摘要。
     */
    MemoryConsolidation consolidate(
            List<MemoryDocument> existing,
            List<MemoryExtraction> candidates,
            CancellationSignal cancellationSignal
    );
}
