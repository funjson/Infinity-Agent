package dev.infinityagent.memory.service;

import java.time.Duration;
import java.util.Objects;

/**
 * 定义阶段一并发窗口、失败上限和全局整合租约。
 */
public record MemoryPipelinePolicy(
        int extractionBatchSize,
        int extractionConcurrency,
        int consolidationBatchSize,
        int maximumExtractionAttempts,
        Duration leaseDuration
) {
    /** 校验批次、尝试次数和租约。 */
    public MemoryPipelinePolicy {
        Objects.requireNonNull(leaseDuration, "leaseDuration 不能为空");
        if (extractionBatchSize < 1 || extractionConcurrency < 1
                || extractionConcurrency > extractionBatchSize
                || consolidationBatchSize < 1
                || maximumExtractionAttempts < 1
                || leaseDuration.isZero() || leaseDuration.isNegative()) {
            throw new IllegalArgumentException("记忆流水线策略非法");
        }
    }

    /** 返回适合单节点起步的默认策略。 */
    public static MemoryPipelinePolicy defaults() {
        return new MemoryPipelinePolicy(4, 2, 32, 3, Duration.ofMinutes(2));
    }
}
