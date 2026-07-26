package dev.infinityagent.controlplane.config;

import dev.infinityagent.governance.GovernancePolicy;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 绑定生产治理的租户限制、模型价格和可信租户请求头开关。
 */
@ConfigurationProperties("infinity.agent.governance")
public class InfinityGovernanceProperties {
    private boolean trustedTenantHeaderEnabled;
    private String tenantHeaderName = "X-Infinity-Tenant";
    private int maximumConcurrentTasks = 8;
    private long dailyInputTokens = 10_000_000;
    private long dailyOutputTokens = 2_000_000;
    private long dailyCostMicros = 100_000_000;
    private Duration maximumTaskDuration = Duration.ofHours(4);
    private Duration deadlineScanInterval = Duration.ofMinutes(1);
    private final Map<String, ModelPrice> modelPrices = new LinkedHashMap<>();

    /**
     * 返回是否信任上游认证网关注入的租户请求头。
     */
    public boolean isTrustedTenantHeaderEnabled() {
        return trustedTenantHeaderEnabled;
    }

    /**
     * 设置是否信任租户请求头。
     */
    public void setTrustedTenantHeaderEnabled(boolean trustedTenantHeaderEnabled) {
        this.trustedTenantHeaderEnabled = trustedTenantHeaderEnabled;
    }

    /**
     * 返回租户请求头名称。
     */
    public String getTenantHeaderName() {
        return tenantHeaderName;
    }

    /**
     * 设置租户请求头名称。
     */
    public void setTenantHeaderName(String tenantHeaderName) {
        this.tenantHeaderName = tenantHeaderName;
    }

    /**
     * 返回租户最大并发任务数。
     */
    public int getMaximumConcurrentTasks() {
        return maximumConcurrentTasks;
    }

    /**
     * 设置租户最大并发任务数。
     */
    public void setMaximumConcurrentTasks(int maximumConcurrentTasks) {
        this.maximumConcurrentTasks = maximumConcurrentTasks;
    }

    /**
     * 返回每日输入 Token 限制。
     */
    public long getDailyInputTokens() {
        return dailyInputTokens;
    }

    /**
     * 设置每日输入 Token 限制。
     */
    public void setDailyInputTokens(long dailyInputTokens) {
        this.dailyInputTokens = dailyInputTokens;
    }

    /**
     * 返回每日输出 Token 限制。
     */
    public long getDailyOutputTokens() {
        return dailyOutputTokens;
    }

    /**
     * 设置每日输出 Token 限制。
     */
    public void setDailyOutputTokens(long dailyOutputTokens) {
        this.dailyOutputTokens = dailyOutputTokens;
    }

    /**
     * 返回每日成本微单位限制。
     */
    public long getDailyCostMicros() {
        return dailyCostMicros;
    }

    /**
     * 设置每日成本微单位限制。
     */
    public void setDailyCostMicros(long dailyCostMicros) {
        this.dailyCostMicros = dailyCostMicros;
    }

    /**
     * 返回单任务最长治理租约。
     */
    public Duration getMaximumTaskDuration() {
        return maximumTaskDuration;
    }

    /**
     * 设置单任务最长治理租约。
     */
    public void setMaximumTaskDuration(Duration maximumTaskDuration) {
        this.maximumTaskDuration = maximumTaskDuration;
    }

    /**
     * 返回治理任务截止时间扫描间隔。
     */
    public Duration getDeadlineScanInterval() {
        return deadlineScanInterval;
    }

    /**
     * 设置治理任务截止时间扫描间隔。
     */
    public void setDeadlineScanInterval(Duration deadlineScanInterval) {
        this.deadlineScanInterval = deadlineScanInterval;
    }

    /**
     * 返回模型精确标识到价格配置的映射。
     */
    public Map<String, ModelPrice> getModelPrices() {
        return modelPrices;
    }

    /**
     * 转换为不依赖 Spring 的治理策略。
     */
    public GovernancePolicy toPolicy() {
        Map<String, GovernancePolicy.TokenPrice> prices = new LinkedHashMap<>();
        modelPrices.forEach((key, value) -> prices.put(key, value.toPrice()));
        if (prices.isEmpty()) {
            // 本地默认价格为零，只用于未配置计费的单租户开发环境。生产部署应显式配置
            // 每个模型价格，并由部署门禁拒绝通配符。
            prices.put("*", new GovernancePolicy.TokenPrice(0, 0));
        }
        return new GovernancePolicy(
                Map.of("default", new GovernancePolicy.Limits(
                        maximumConcurrentTasks,
                        dailyInputTokens,
                        dailyOutputTokens,
                        dailyCostMicros,
                        maximumTaskDuration
                )),
                prices
        );
    }

    /**
     * 保存一个模型每百万输入和输出 Token 的微单位价格。
     */
    public static class ModelPrice {
        private long inputMicrosPerMillion;
        private long outputMicrosPerMillion;

        /**
         * 返回每百万输入 Token 价格。
         */
        public long getInputMicrosPerMillion() {
            return inputMicrosPerMillion;
        }

        /**
         * 设置每百万输入 Token 价格。
         */
        public void setInputMicrosPerMillion(long inputMicrosPerMillion) {
            this.inputMicrosPerMillion = inputMicrosPerMillion;
        }

        /**
         * 返回每百万输出 Token 价格。
         */
        public long getOutputMicrosPerMillion() {
            return outputMicrosPerMillion;
        }

        /**
         * 设置每百万输出 Token 价格。
         */
        public void setOutputMicrosPerMillion(long outputMicrosPerMillion) {
            this.outputMicrosPerMillion = outputMicrosPerMillion;
        }

        /**
         * 转换为领域价格。
         */
        private GovernancePolicy.TokenPrice toPrice() {
            return new GovernancePolicy.TokenPrice(
                    inputMicrosPerMillion,
                    outputMicrosPerMillion
            );
        }
    }
}
