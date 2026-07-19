package dev.infinityagent.controlplane.config;

import dev.infinityagent.runtime.config.AgentHarnessConfig;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * 绑定并校验 Agent Runtime 的外部化配置。
 */
@Validated
@ConfigurationProperties("infinity.agent.runtime")
public class InfinityAgentRuntimeProperties {
    @Min(1)
    private int maxSteps = 16;
    @Min(1)
    private int maxOutputTokens = 8192;
    private boolean parallelToolCalls = true;
    @Min(0)
    private int modelMaxRetries = 3;
    @NotNull
    private Duration retryInitialDelay = Duration.ofMillis(200);
    @NotNull
    private Duration retryMaximumDelay = Duration.ofSeconds(5);
    @NotNull
    private Duration gracefulCancellationTimeout = Duration.ofMillis(100);
    @NotNull
    private Duration taskLeaseDuration = Duration.ofSeconds(30);
    @NotNull
    private Duration recoveryScanInterval = Duration.ofSeconds(10);
    @Min(1)
    private int maxConcurrentTasks = 8;
    @Min(1)
    private int submissionQueueCapacity = 512;
    /**
     * 把外部化配置转换成不可变 Harness 配置。
     */
    public AgentHarnessConfig toHarnessConfig() {
        return new AgentHarnessConfig(
                maxSteps,
                maxOutputTokens,
                parallelToolCalls,
                modelMaxRetries,
                retryInitialDelay,
                retryMaximumDelay,
                gracefulCancellationTimeout,
                taskLeaseDuration,
                maxConcurrentTasks,
                submissionQueueCapacity
        );
    }
    /**
     * 获取配置或状态字段 {@code MaxSteps} 的当前值。
     */
    public int getMaxSteps() {
        return maxSteps;
    }
    /**
     * 设置配置字段 {@code MaxSteps}，后续校验会在配置绑定阶段执行。
     */
    public void setMaxSteps(int maxSteps) {
        this.maxSteps = maxSteps;
    }
    /**
     * 获取配置或状态字段 {@code MaxOutputTokens} 的当前值。
     */
    public int getMaxOutputTokens() {
        return maxOutputTokens;
    }
    /**
     * 设置配置字段 {@code MaxOutputTokens}，后续校验会在配置绑定阶段执行。
     */
    public void setMaxOutputTokens(int maxOutputTokens) {
        this.maxOutputTokens = maxOutputTokens;
    }
    /**
     * 返回是否允许模型在同一步骤中提出可并行工具调用。
     */
    public boolean isParallelToolCalls() {
        return parallelToolCalls;
    }
    /**
     * 设置配置字段 {@code ParallelToolCalls}，后续校验会在配置绑定阶段执行。
     */
    public void setParallelToolCalls(boolean parallelToolCalls) {
        this.parallelToolCalls = parallelToolCalls;
    }
    /**
     * 获取配置或状态字段 {@code ModelMaxRetries} 的当前值。
     */
    public int getModelMaxRetries() {
        return modelMaxRetries;
    }
    /**
     * 设置配置字段 {@code ModelMaxRetries}，后续校验会在配置绑定阶段执行。
     */
    public void setModelMaxRetries(int modelMaxRetries) {
        this.modelMaxRetries = modelMaxRetries;
    }
    /**
     * 获取配置或状态字段 {@code RetryInitialDelay} 的当前值。
     */
    public Duration getRetryInitialDelay() {
        return retryInitialDelay;
    }
    /**
     * 设置配置字段 {@code RetryInitialDelay}，后续校验会在配置绑定阶段执行。
     */
    public void setRetryInitialDelay(Duration retryInitialDelay) {
        this.retryInitialDelay = retryInitialDelay;
    }
    /**
     * 获取配置或状态字段 {@code RetryMaximumDelay} 的当前值。
     */
    public Duration getRetryMaximumDelay() {
        return retryMaximumDelay;
    }
    /**
     * 设置配置字段 {@code RetryMaximumDelay}，后续校验会在配置绑定阶段执行。
     */
    public void setRetryMaximumDelay(Duration retryMaximumDelay) {
        this.retryMaximumDelay = retryMaximumDelay;
    }
    /**
     * 获取配置或状态字段 {@code GracefulCancellationTimeout} 的当前值。
     */
    public Duration getGracefulCancellationTimeout() {
        return gracefulCancellationTimeout;
    }
    /**
     * 设置配置字段 {@code GracefulCancellationTimeout}，后续校验会在配置绑定阶段执行。
     */
    public void setGracefulCancellationTimeout(Duration gracefulCancellationTimeout) {
        this.gracefulCancellationTimeout = gracefulCancellationTimeout;
    }
    /**
     * 获取配置或状态字段 {@code TaskLeaseDuration} 的当前值。
     */
    public Duration getTaskLeaseDuration() {
        return taskLeaseDuration;
    }
    /**
     * 设置配置字段 {@code TaskLeaseDuration}，后续校验会在配置绑定阶段执行。
     */
    public void setTaskLeaseDuration(Duration taskLeaseDuration) {
        this.taskLeaseDuration = taskLeaseDuration;
    }
    /**
     * 获取控制面周期扫描失效任务租约的固定延迟。
     */
    public Duration getRecoveryScanInterval() {
        return recoveryScanInterval;
    }
    /**
     * 设置控制面周期扫描失效任务租约的固定延迟。
     */
    public void setRecoveryScanInterval(Duration recoveryScanInterval) {
        this.recoveryScanInterval = recoveryScanInterval;
    }
    /**
     * 获取配置或状态字段 {@code MaxConcurrentTasks} 的当前值。
     */
    public int getMaxConcurrentTasks() {
        return maxConcurrentTasks;
    }
    /**
     * 设置配置字段 {@code MaxConcurrentTasks}，后续校验会在配置绑定阶段执行。
     */
    public void setMaxConcurrentTasks(int maxConcurrentTasks) {
        this.maxConcurrentTasks = maxConcurrentTasks;
    }
    /**
     * 获取配置或状态字段 {@code SubmissionQueueCapacity} 的当前值。
     */
    public int getSubmissionQueueCapacity() {
        return submissionQueueCapacity;
    }
    /**
     * 设置配置字段 {@code SubmissionQueueCapacity}，后续校验会在配置绑定阶段执行。
     */
    public void setSubmissionQueueCapacity(int submissionQueueCapacity) {
        this.submissionQueueCapacity = submissionQueueCapacity;
    }
}
