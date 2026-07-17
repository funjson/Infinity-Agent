package dev.infinityagent.tool.definition;

import java.time.Duration;
import java.util.Objects;

/**
 * 描述工具能力、副作用、风险、并行语义、幂等性和超时。
 */
public record ToolDefinition(
        String name,
        String description,
        String inputSchemaJson,
        ToolSideEffect sideEffect,
        ToolRisk defaultRisk,
        ToolParallelism parallelism,
        ToolIdempotency idempotency,
        Duration timeout
) {
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration DEFAULT_MUTATION_TIMEOUT = Duration.ofMinutes(5);

    /**
     * 校验工具名称、说明、参数结构、副作用、风险、并行语义、幂等性和超时配置。
     */
    public ToolDefinition {
        name = requireText(name, "name");
        description = requireText(description, "description");
        inputSchemaJson = requireText(inputSchemaJson, "inputSchemaJson");
        Objects.requireNonNull(sideEffect, "sideEffect must not be null");
        Objects.requireNonNull(defaultRisk, "defaultRisk must not be null");
        Objects.requireNonNull(parallelism, "parallelism must not be null");
        Objects.requireNonNull(idempotency, "idempotency must not be null");
        Objects.requireNonNull(timeout, "timeout must not be null");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
    }

        /**
     * 根据副作用等级推导默认并行方式、幂等性和超时时间，并创建工具定义。
     */
    public ToolDefinition(
            String name,
            String description,
            String inputSchemaJson,
            ToolSideEffect sideEffect,
            ToolRisk defaultRisk
    ) {
        this(
                name,
                description,
                inputSchemaJson,
                sideEffect,
                defaultRisk,
                sideEffect == ToolSideEffect.READ_ONLY
                        ? ToolParallelism.PARALLEL_SAFE
                        : ToolParallelism.EXCLUSIVE,
                sideEffect == ToolSideEffect.READ_ONLY
                        ? ToolIdempotency.IDEMPOTENT
                        : ToolIdempotency.NON_IDEMPOTENT,
                sideEffect == ToolSideEffect.READ_ONLY
                        ? DEFAULT_READ_TIMEOUT
                        : DEFAULT_MUTATION_TIMEOUT
        );
    }
    /**
     * 判断工具是否可能改变工作区或外部状态。
     */
    public boolean mutatesWorldState() {
        return sideEffect != ToolSideEffect.READ_ONLY;
    }

    /**
     * 校验文本参数非空且去除首尾空白，校验失败时使用字段名称构造稳定异常。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return normalized;
    }
}
