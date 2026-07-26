package dev.infinityagent.goal.tool;

import dev.infinityagent.goal.plan.PlanOperationException;
import dev.infinityagent.goal.plan.PlanService;
import dev.infinityagent.goal.plan.TaskPlan;
import dev.infinityagent.goal.plan.UpdatePlanCommand;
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
 * 把 Codex update_plan 完整快照语义适配为 AgentTool。
 */
public final class UpdatePlanTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "update_plan",
            "用完整步骤列表更新当前任务计划；最多一个步骤可以处于 IN_PROGRESS。",
            """
                    {"type":"object","additionalProperties":false,"required":["plan"],"properties":{"explanation":{"type":"string"},"plan":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["step","status"],"properties":{"step":{"type":"string","minLength":1},"status":{"type":"string","enum":["PENDING","IN_PROGRESS","COMPLETED"]}}}}}}
                    """,
            ToolSideEffect.RUNTIME_STATE_WRITE,
            ToolRisk.LOW,
            ToolParallelism.EXCLUSIVE,
            ToolIdempotency.NON_IDEMPOTENT,
            Duration.ofSeconds(10)
    );

    private final PlanService planService;
    private final GoalToolArgumentCodec codec;

    /**
     * 创建 update_plan 工具。
     *
     * @param planService Plan 应用服务
     * @param codec JSON 协议编解码端口
     */
    public UpdatePlanTool(PlanService planService, GoalToolArgumentCodec codec) {
        this.planService = Objects.requireNonNull(planService, "planService must not be null");
        this.codec = Objects.requireNonNull(codec, "codec must not be null");
    }

    /**
     * 返回 update_plan 的完整快照结构和排他写入语义。
     */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /**
     * 严格解析并替换当前 Task 的完整计划快照。
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        Objects.requireNonNull(call, "call must not be null");
        Objects.requireNonNull(context, "context must not be null");
        try {
            UpdatePlanArguments arguments = codec.decodeUpdatePlan(call.argumentsJson());
            TaskPlan updated = planService.updatePlan(new UpdatePlanCommand(
                    context.threadId(),
                    context.turnId(),
                    context.taskId(),
                    arguments.explanation(),
                    arguments.plan()
            ));
            return ToolResult.success(call.callId(), codec.encodePlan(updated));
        } catch (PlanOperationException exception) {
            return ToolResult.modelVisibleFailure(
                    call.callId(),
                    exception.errorCode().name(),
                    exception.getMessage()
            );
        } catch (IllegalArgumentException exception) {
            return ToolResult.modelVisibleFailure(
                    call.callId(),
                    "INVALID_PLAN_ARGUMENTS",
                    "update_plan 参数不符合工具结构"
            );
        }
    }
}
