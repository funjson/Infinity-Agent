package dev.infinityagent.goal.tool;

import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.service.GoalOperationException;
import dev.infinityagent.goal.service.GoalService;
import dev.infinityagent.goal.service.UpdateGoalStatusCommand;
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
import java.util.Optional;

/**
 * 把 Codex update_goal 模型工具语义适配为带采样栅栏的 AgentTool。
 */
public final class UpdateGoalTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "update_goal",
            "仅在目标真实完成时更新为 COMPLETE；同一阻塞条件至少连续三个 Goal Turn 出现且已无法取得有效进展时才更新为 BLOCKED。",
            "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"status\"],\"properties\":{\"status\":{\"type\":\"string\",\"enum\":[\"COMPLETE\",\"BLOCKED\"]}}}",
            ToolSideEffect.RUNTIME_STATE_WRITE,
            ToolRisk.LOW,
            ToolParallelism.EXCLUSIVE,
            ToolIdempotency.NON_IDEMPOTENT,
            Duration.ofSeconds(10)
    );

    private final GoalService goalService;
    private final GoalToolArgumentCodec codec;
    private final GoalRevisionFenceResolver fenceResolver;

    /**
     * 创建必须使用模型采样时 Goal 栅栏的 update_goal 工具。
     *
     * @param goalService Goal 应用服务
     * @param codec JSON 协议编解码端口
     * @param fenceResolver Step Context 的 Goal 栅栏解析端口
     */
    public UpdateGoalTool(
            GoalService goalService,
            GoalToolArgumentCodec codec,
            GoalRevisionFenceResolver fenceResolver
    ) {
        this.goalService = Objects.requireNonNull(goalService, "goalService must not be null");
        this.codec = Objects.requireNonNull(codec, "codec must not be null");
        this.fenceResolver = Objects.requireNonNull(fenceResolver, "fenceResolver must not be null");
    }

    /**
     * 返回 update_goal 的受限状态结构和排他写入语义。
     */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /**
     * 使用模型采样时的 Goal 栅栏更新状态，拒绝修改后来替换或推进的 Goal。
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        Objects.requireNonNull(call, "call must not be null");
        Objects.requireNonNull(context, "context must not be null");
        try {
            UpdateGoalArguments arguments = codec.decodeUpdateGoal(call.argumentsJson());
            Optional<GoalRevisionFence> fence = fenceResolver.resolve(context);
            if (fence.isEmpty()) {
                return ToolResult.modelVisibleFailure(
                        call.callId(),
                        "GOAL_FENCE_MISSING",
                        "当前 Step 未绑定模型采样时的 Goal 快照"
                );
            }
            ThreadGoal current = goalService.getGoal(context.threadId()).orElse(null);
            if (current == null || !current.goalId().equals(fence.orElseThrow().goalId())) {
                return ToolResult.modelVisibleFailure(
                        call.callId(),
                        "STALE_GOAL_IDENTITY",
                        "模型采样后 Goal 已被清除或替换，请基于当前目标重新采样"
                );
            }
            if (current.status() != GoalStatus.ACTIVE
                    && current.status() != GoalStatus.BUDGET_LIMITED) {
                return ToolResult.modelVisibleFailure(
                        call.callId(),
                        "GOAL_NOT_ACTIVE",
                        "当前 Goal 已被用户或系统停止，旧模型输出不能更新其状态"
                );
            }
            ThreadGoal updated = goalService.updateGoalFromModel(new UpdateGoalStatusCommand(
                    context.threadId(),
                    // Token/时间记账可以在同一模型响应期间推进 revision。Codex 的工具
                    // 以 goal identity 保护替换竞争；这里在确认 goalId 未变化后使用当前
                    // revision 做最终 CAS，同时仍拒绝旧 Step 污染后来替换的 Goal。
                    current.fence(),
                    arguments.status()
            ));
            return ToolResult.success(call.callId(), codec.encodeGoal(Optional.of(updated)));
        } catch (GoalOperationException exception) {
            return ToolResult.modelVisibleFailure(
                    call.callId(),
                    exception.errorCode().name(),
                    exception.getMessage()
            );
        } catch (IllegalArgumentException exception) {
            return ToolResult.modelVisibleFailure(
                    call.callId(),
                    "INVALID_GOAL_ARGUMENTS",
                    "update_goal 参数不符合工具结构"
            );
        }
    }
}
