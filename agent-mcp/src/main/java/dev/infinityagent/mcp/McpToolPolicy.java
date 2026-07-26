package dev.infinityagent.mcp;

import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;

import java.time.Duration;
import java.util.Objects;

/**
 * 保存管理员为 MCP 工具确定的内部安全契约。
 */
public record McpToolPolicy(
        ToolSideEffect sideEffect,
        ToolRisk risk,
        ToolParallelism parallelism,
        ToolIdempotency idempotency,
        Duration timeout
) {
    /** 校验完整策略。 */
    public McpToolPolicy {
        Objects.requireNonNull(sideEffect, "sideEffect 不能为空");
        Objects.requireNonNull(risk, "risk 不能为空");
        Objects.requireNonNull(parallelism, "parallelism 不能为空");
        Objects.requireNonNull(idempotency, "idempotency 不能为空");
        Objects.requireNonNull(timeout, "timeout 不能为空");
    }

    /** 返回不能信任远端注解时使用的保守策略。 */
    public static McpToolPolicy conservative() {
        return new McpToolPolicy(
                ToolSideEffect.EXTERNAL_SYSTEM_WRITE,
                ToolRisk.HIGH,
                ToolParallelism.EXCLUSIVE,
                ToolIdempotency.NON_IDEMPOTENT,
                Duration.ofMinutes(2)
        );
    }
}
