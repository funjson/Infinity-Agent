package dev.infinityagent.controlplane.config;

import dev.infinityagent.memory.service.MemoryPipelinePolicy;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 保存阶段九长期记忆后台处理、模型和上下文预算配置。
 */
@ConfigurationProperties("infinity.agent.memory")
public class InfinityMemoryProperties {
    private boolean enabled;
    private String providerId = "fake";
    private String modelId = "deterministic-v1";
    private Duration scanInterval = Duration.ofMinutes(1);
    private Duration leaseDuration = Duration.ofMinutes(2);
    private int extractionBatchSize = 4;
    private int extractionConcurrency = 2;
    private int consolidationBatchSize = 32;
    private int maximumExtractionAttempts = 3;
    private int maximumSourceCharacters = 120_000;
    private int maximumOutputTokens = 4_096;
    private int summaryContextCharacters = 8_000;

    /** 返回是否启用长期记忆流水线。 */
    public boolean isEnabled() {
        return enabled;
    }

    /** 设置是否启用长期记忆流水线。 */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** 返回记忆任务使用的 Provider。 */
    public String getProviderId() {
        return providerId;
    }

    /** 设置记忆任务使用的 Provider。 */
    public void setProviderId(String providerId) {
        this.providerId = providerId;
    }

    /** 返回记忆任务使用的模型。 */
    public String getModelId() {
        return modelId;
    }

    /** 设置记忆任务使用的模型。 */
    public void setModelId(String modelId) {
        this.modelId = modelId;
    }

    /** 返回后台扫描间隔。 */
    public Duration getScanInterval() {
        return scanInterval;
    }

    /** 设置后台扫描间隔。 */
    public void setScanInterval(Duration scanInterval) {
        this.scanInterval = scanInterval;
    }

    /** 返回租约时长。 */
    public Duration getLeaseDuration() {
        return leaseDuration;
    }

    /** 设置租约时长。 */
    public void setLeaseDuration(Duration leaseDuration) {
        this.leaseDuration = leaseDuration;
    }

    /** 返回阶段一批次。 */
    public int getExtractionBatchSize() {
        return extractionBatchSize;
    }

    /** 设置阶段一批次。 */
    public void setExtractionBatchSize(int extractionBatchSize) {
        this.extractionBatchSize = extractionBatchSize;
    }

    /** 返回阶段一最大并发。 */
    public int getExtractionConcurrency() {
        return extractionConcurrency;
    }

    /** 设置阶段一最大并发。 */
    public void setExtractionConcurrency(int extractionConcurrency) {
        this.extractionConcurrency = extractionConcurrency;
    }

    /** 返回阶段二批次。 */
    public int getConsolidationBatchSize() {
        return consolidationBatchSize;
    }

    /** 设置阶段二批次。 */
    public void setConsolidationBatchSize(int consolidationBatchSize) {
        this.consolidationBatchSize = consolidationBatchSize;
    }

    /** 返回阶段一最大尝试次数。 */
    public int getMaximumExtractionAttempts() {
        return maximumExtractionAttempts;
    }

    /** 设置阶段一最大尝试次数。 */
    public void setMaximumExtractionAttempts(int maximumExtractionAttempts) {
        this.maximumExtractionAttempts = maximumExtractionAttempts;
    }

    /** 返回单个 Rollout 的最大记忆输入字符数。 */
    public int getMaximumSourceCharacters() {
        return maximumSourceCharacters;
    }

    /** 设置单个 Rollout 的最大记忆输入字符数。 */
    public void setMaximumSourceCharacters(int maximumSourceCharacters) {
        this.maximumSourceCharacters = maximumSourceCharacters;
    }

    /** 返回记忆模型最大输出 Token。 */
    public int getMaximumOutputTokens() {
        return maximumOutputTokens;
    }

    /** 设置记忆模型最大输出 Token。 */
    public void setMaximumOutputTokens(int maximumOutputTokens) {
        this.maximumOutputTokens = maximumOutputTokens;
    }

    /** 返回初始上下文允许注入的记忆摘要字符数。 */
    public int getSummaryContextCharacters() {
        return summaryContextCharacters;
    }

    /** 设置初始上下文允许注入的记忆摘要字符数。 */
    public void setSummaryContextCharacters(int summaryContextCharacters) {
        this.summaryContextCharacters = summaryContextCharacters;
    }

    /** 转换为不依赖 Spring 的记忆流水线策略。 */
    public MemoryPipelinePolicy toPolicy() {
        return new MemoryPipelinePolicy(
                extractionBatchSize,
                extractionConcurrency,
                consolidationBatchSize,
                maximumExtractionAttempts,
                leaseDuration
        );
    }
}
