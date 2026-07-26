package dev.infinityagent.governance;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.model.output.ModelUsage;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * 保存租户硬限制和模型计价快照。
 *
 * @param tenantLimits 租户限制；缺失租户使用 default 条目
 * @param modelPrices 模型每百万 Token 的微单位价格
 */
public record GovernancePolicy(
        Map<String, Limits> tenantLimits,
        Map<String, TokenPrice> modelPrices
) {
    /**
     * 校验并复制治理配置。
     */
    public GovernancePolicy {
        tenantLimits = Map.copyOf(Objects.requireNonNull(tenantLimits, "tenantLimits 不能为空"));
        modelPrices = Map.copyOf(Objects.requireNonNull(modelPrices, "modelPrices 不能为空"));
        if (!tenantLimits.containsKey(TenantRef.defaultRef().value())) {
            throw new IllegalArgumentException("治理策略必须提供 default 租户限制");
        }
    }

    /**
     * 返回指定租户的限制，未单独配置时使用 default。
     */
    public Limits limits(TenantRef tenantRef) {
        return tenantLimits.getOrDefault(
                tenantRef.value(),
                tenantLimits.get(TenantRef.defaultRef().value())
        );
    }

    /**
     * 根据模型精确标识估算本次调用成本。
     *
     * <p>开启成本硬限制时，未知价格模型必须在准入配置阶段被拒绝，不能按零成本放行。</p>
     */
    public long estimateCostMicros(ModelRef modelRef, ModelUsage usage) {
        TokenPrice price = modelPrices.getOrDefault(modelKey(modelRef), modelPrices.get("*"));
        if (price == null) {
            throw new IllegalStateException("模型缺少经过审核的成本配置");
        }
        return price.estimate(usage);
    }

    /**
     * 创建本地单租户开发默认策略。
     */
    public static GovernancePolicy developmentDefaults() {
        return new GovernancePolicy(
                Map.of("default", new Limits(
                        8,
                        10_000_000,
                        2_000_000,
                        100_000_000,
                        Duration.ofHours(4)
                )),
                Map.of("*", new TokenPrice(0, 0))
        );
    }

    /**
     * 生成 Provider 与模型组合的稳定计价键。
     */
    private static String modelKey(ModelRef modelRef) {
        return modelRef.providerId() + "/" + modelRef.modelId();
    }

    /**
     * 定义租户并发、每日 Token、每日成本和单任务时长硬限制。
     *
     * @param maximumConcurrentTasks 最大并发任务
     * @param dailyInputTokens 每日输入 Token
     * @param dailyOutputTokens 每日输出 Token
     * @param dailyCostMicros 每日成本微单位
     * @param maximumTaskDuration 单任务最长占用时间
     */
    public record Limits(
            int maximumConcurrentTasks,
            long dailyInputTokens,
            long dailyOutputTokens,
            long dailyCostMicros,
            Duration maximumTaskDuration
    ) {
        /**
         * 校验所有硬限制均为正数。
         */
        public Limits {
            if (maximumConcurrentTasks < 1
                    || dailyInputTokens < 1
                    || dailyOutputTokens < 1
                    || dailyCostMicros < 1
                    || maximumTaskDuration == null
                    || maximumTaskDuration.isZero()
                    || maximumTaskDuration.isNegative()) {
                throw new IllegalArgumentException("生产治理限制必须为正数");
            }
        }
    }

    /**
     * 定义每百万输入和输出 Token 的微单位价格。
     *
     * @param inputMicrosPerMillion 输入价格
     * @param outputMicrosPerMillion 输出价格
     */
    public record TokenPrice(long inputMicrosPerMillion, long outputMicrosPerMillion) {
        /**
         * 校验模型价格不能为负数。
         */
        public TokenPrice {
            if (inputMicrosPerMillion < 0 || outputMicrosPerMillion < 0) {
                throw new IllegalArgumentException("模型 Token 价格不能为负数");
            }
        }

        /**
         * 使用向上取整避免小调用被系统性记为零成本。
         */
        public long estimate(ModelUsage usage) {
            long input = multiplyAndCeil(usage.inputTokens(), inputMicrosPerMillion);
            long output = multiplyAndCeil(usage.outputTokens(), outputMicrosPerMillion);
            return Math.addExact(input, output);
        }

        /**
         * 计算 Token 与每百万价格的向上取整乘积。
         */
        private static long multiplyAndCeil(long tokens, long price) {
            if (tokens == 0 || price == 0) {
                return 0;
            }
            return Math.addExact(Math.multiplyExact(tokens, price), 999_999L) / 1_000_000L;
        }
    }
}
