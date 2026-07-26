package dev.infinityagent.controlplane.config;

import dev.infinityagent.compaction.model.CompactionPolicy;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 绑定阶段八自动上下文压缩配置。
 */
@ConfigurationProperties(prefix = "infinity.agent.compaction")
public class InfinityCompactionProperties {
    private boolean enabled = true;
    private int maximumContextTokens = 128_000;
    private int triggerTokens = 96_000;
    private int retainRecentEntries = 12;
    private int maximumSummaryCharacters = 24_000;
    private int maximumAttempts = 2;

    /** 返回是否启用采样安全点自动压缩。 */
    public boolean isEnabled() {
        return enabled;
    }

    /** 设置是否启用采样安全点自动压缩。 */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** 返回上下文硬预算。 */
    public int getMaximumContextTokens() {
        return maximumContextTokens;
    }

    /** 设置上下文硬预算。 */
    public void setMaximumContextTokens(int maximumContextTokens) {
        this.maximumContextTokens = maximumContextTokens;
    }

    /** 返回自动压缩触发阈值。 */
    public int getTriggerTokens() {
        return triggerTokens;
    }

    /** 设置自动压缩触发阈值。 */
    public void setTriggerTokens(int triggerTokens) {
        this.triggerTokens = triggerTokens;
    }

    /** 返回压缩后保留的最近条目数。 */
    public int getRetainRecentEntries() {
        return retainRecentEntries;
    }

    /** 设置压缩后保留的最近条目数。 */
    public void setRetainRecentEntries(int retainRecentEntries) {
        this.retainRecentEntries = retainRecentEntries;
    }

    /** 返回摘要最大字符数。 */
    public int getMaximumSummaryCharacters() {
        return maximumSummaryCharacters;
    }

    /** 设置摘要最大字符数。 */
    public void setMaximumSummaryCharacters(int maximumSummaryCharacters) {
        this.maximumSummaryCharacters = maximumSummaryCharacters;
    }

    /** 返回压缩器最大尝试次数。 */
    public int getMaximumAttempts() {
        return maximumAttempts;
    }

    /** 设置压缩器最大尝试次数。 */
    public void setMaximumAttempts(int maximumAttempts) {
        this.maximumAttempts = maximumAttempts;
    }

    /** 转换为不依赖 Spring 的压缩策略。 */
    public CompactionPolicy toPolicy() {
        return new CompactionPolicy(
                maximumContextTokens,
                triggerTokens,
                retainRecentEntries,
                maximumSummaryCharacters,
                maximumAttempts
        );
    }
}
