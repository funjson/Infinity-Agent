package dev.infinityagent.runtime.config;

import java.time.Duration;
import java.util.Objects;

/**
 * 集中定义 Harness、调度器、模型重试和输入队列的运行限制。
 */
public record AgentHarnessConfig(
        int maxSteps,
        int maxOutputTokens,
        boolean parallelToolCalls,
        int modelMaxRetries,
        Duration retryInitialDelay,
        Duration retryMaximumDelay,
        Duration gracefulCancellationTimeout,
        Duration taskLeaseDuration,
        int maxConcurrentTasks,
        int submissionQueueCapacity
) {
    /**
     * 校验步骤预算、模型重试、取消宽限期、租约、并发数和提交队列容量。
     */
    public AgentHarnessConfig {
        if (maxSteps < 1
                || maxOutputTokens < 1
                || modelMaxRetries < 0
                || maxConcurrentTasks < 1
                || submissionQueueCapacity < 1) {
            throw new IllegalArgumentException("numeric harness limits are invalid");
        }
        requirePositive(retryInitialDelay, "retryInitialDelay");
        requirePositive(retryMaximumDelay, "retryMaximumDelay");
        requirePositive(gracefulCancellationTimeout, "gracefulCancellationTimeout");
        requirePositive(taskLeaseDuration, "taskLeaseDuration");
        if (retryInitialDelay.compareTo(retryMaximumDelay) > 0) {
            throw new IllegalArgumentException("retryInitialDelay cannot exceed retryMaximumDelay");
        }
    }
    /**
     * 创建适合本地开发与确定性验收的默认运行限制。
     */
    public static AgentHarnessConfig defaults() {
        return new AgentHarnessConfig(
                16,
                8192,
                true,
                3,
                Duration.ofMillis(200),
                Duration.ofSeconds(5),
                Duration.ofMillis(100),
                Duration.ofSeconds(30),
                8,
                512
        );
    }

    /**
     * 校验持续时间严格大于零，并返回校验通过的值。
     */
    private static void requirePositive(Duration value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isNegative() || value.isZero()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
    }
}
