package dev.infinityagent.goal.tool;

import dev.infinityagent.goal.service.GoalService;
import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;

import java.time.Duration;
import java.util.Objects;

/**
 * 把 Codex get_goal 语义适配为只读 AgentTool。
 */
public final class GetGoalTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "get_goal",
            "读取当前 Thread 的 Goal、状态、预算和累计使用量。",
            "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{}}",
            ToolSideEffect.READ_ONLY,
            ToolRisk.LOW,
            ToolParallelism.PARALLEL_SAFE,
            ToolIdempotency.IDEMPOTENT,
            Duration.ofSeconds(10)
    );

    private final GoalService goalService;
    private final GoalToolArgumentCodec codec;

    /**
     * 创建 get_goal 工具。
     *
     * @param goalService Goal 应用服务
     * @param codec JSON 协议编码端口
     */
    public GetGoalTool(GoalService goalService, GoalToolArgumentCodec codec) {
        this.goalService = Objects.requireNonNull(goalService, "goalService must not be null");
        this.codec = Objects.requireNonNull(codec, "codec must not be null");
    }

    /**
     * 返回 get_goal 的空参数结构和并行安全只读语义。
     */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /**
     * 查询并编码当前 Thread Goal，不把不存在视为工具失败。
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        Objects.requireNonNull(call, "call must not be null");
        Objects.requireNonNull(context, "context must not be null");
        return ToolResult.success(
                call.callId(),
                codec.encodeGoal(goalService.getGoal(context.threadId()))
        );
    }
}
