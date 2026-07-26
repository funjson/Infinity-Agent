package dev.infinityagent.goal.tool;

import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.service.CreateGoalCommand;
import dev.infinityagent.goal.service.GoalOperationException;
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
import java.util.Optional;

/**
 * 把 Codex create_goal 语义适配为 Infinity AgentTool。
 */
public final class CreateGoalTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "create_goal",
            "仅在用户或系统明确要求时创建 Goal；不要从普通任务自行推断。"
                    + "仅在用户明确要求 Token 预算时设置 token_budget。未完成 Goal 存在时会失败。",
            """
                    {"type":"object","additionalProperties":false,"required":["objective"],"properties":{"objective":{"type":"string","minLength":1},"token_budget":{"type":"integer","minimum":1}}}
                    """,
            ToolSideEffect.RUNTIME_STATE_WRITE,
            ToolRisk.LOW,
            ToolParallelism.EXCLUSIVE,
            ToolIdempotency.NON_IDEMPOTENT,
            Duration.ofSeconds(10)
    );

    private final GoalService goalService;
    private final GoalToolArgumentCodec codec;

    /**
     * 创建 create_goal 工具适配器。
     *
     * @param goalService Goal 应用服务
     * @param codec JSON 协议编解码端口
     */
    public CreateGoalTool(
            GoalService goalService,
            GoalToolArgumentCodec codec
    ) {
        this.goalService = Objects.requireNonNull(goalService, "goalService must not be null");
        this.codec = Objects.requireNonNull(codec, "codec must not be null");
    }

    /**
     * 返回 create_goal 的严格参数结构和排他写入语义。
     */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /**
     * 严格解析参数并调用 Goal 服务创建持久化目标。
     *
     * <p>与 Codex create_goal 工具一致，“仅在显式请求时调用”属于模型可见工具描述和
     * 开发者指令契约，而不是在执行器里再次使用关键词或来源元数据猜测意图。</p>
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        Objects.requireNonNull(call, "call must not be null");
        Objects.requireNonNull(context, "context must not be null");
        try {
            CreateGoalArguments arguments = codec.decodeCreateGoal(call.argumentsJson());
            ThreadGoal created = goalService.createGoal(new CreateGoalCommand(
                    context.threadId(),
                    arguments.objective(),
                    arguments.tokenBudget()
            ));
            return ToolResult.success(call.callId(), codec.encodeGoal(Optional.of(created)));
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
                    "create_goal 参数不符合工具结构"
            );
        }
    }
}
