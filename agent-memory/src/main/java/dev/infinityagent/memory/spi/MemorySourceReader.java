package dev.infinityagent.memory.spi;

import dev.infinityagent.memory.model.MemoryCandidate;
import dev.infinityagent.memory.model.MemorySource;

/**
 * 从 canonical Rollout 构造阶段一记忆输入。
 */
@FunctionalInterface
public interface MemorySourceReader {
    /**
     * 读取并过滤候选对应 Rollout。
     *
     * @param candidate 已认领候选
     * @return 可交给记忆模型的来源
     */
    MemorySource read(MemoryCandidate candidate);
}
