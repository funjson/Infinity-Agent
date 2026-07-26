package dev.infinityagent.controlplane.goal;

import dev.infinityagent.goal.service.GoalOperationException;
import dev.infinityagent.goal.service.GoalService;
import dev.infinityagent.goal.service.RecordGoalUsageCommand;
import dev.infinityagent.goal.tool.GoalRevisionFenceResolver;
import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.runtime.goal.GoalUsageTracker;
import dev.infinityagent.runtime.step.StepContextSnapshot;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.tool.execution.ToolContext;

import java.time.Duration;
import java.time.Clock;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * 把 Runtime 模型采样使用量按 Step Goal fence 记入持久化 Goal。
 */
public final class GoalUsageTrackerAdapter implements GoalUsageTracker {
    private final GoalService goalService;
    private final GoalRevisionFenceResolver fenceResolver;
    private final AgentStateStore stateStore;
    private final Clock clock;

    /**
     * 创建带旧 Goal 防串写保护的使用量适配器。
     *
     * @param goalService Goal 服务
     * @param fenceResolver Step Goal fence 解析器
     * @param stateStore 用于把预算提示写入当前 Turn 的持久化 Steer Inbox
     * @param clock Runtime 统一时钟
     */
    public GoalUsageTrackerAdapter(
            GoalService goalService,
            GoalRevisionFenceResolver fenceResolver,
            AgentStateStore stateStore,
            Clock clock
    ) {
        this.goalService = Objects.requireNonNull(goalService, "goalService 不能为空");
        this.fenceResolver = Objects.requireNonNull(fenceResolver, "fenceResolver 不能为空");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
    }

    /**
     * 使用采样时 goalId 原子记账；没有活动 Goal 的普通 Turn 不产生额外写入。
     */
    @Override
    public void record(StepContextSnapshot step, ModelUsage usage, Duration elapsed) {
        Objects.requireNonNull(step, "step 不能为空");
        Objects.requireNonNull(usage, "usage 不能为空");
        Objects.requireNonNull(elapsed, "elapsed 不能为空");
        ToolContext lookupContext = new ToolContext(
                step.turn().threadId(),
                step.turn().turnId(),
                step.turn().taskId(),
                step.stepId(),
                step.fingerprint(),
                step.worldState().workspaceRevision(),
                step.turn().taskAttempt(),
                dev.infinityagent.domain.cancellation.CancellationSignal.NONE
        );
        fenceResolver.resolve(lookupContext).ifPresent(fence -> {
            try {
                ThreadGoal updated = goalService.recordUsage(new RecordGoalUsageCommand(
                        step.stepId(),
                        step.turn().threadId(),
                        fence.goalId(),
                        Math.addExact(usage.inputTokens(), usage.outputTokens()),
                        Math.max(0, elapsed.toSeconds())
                ));
                if (updated.status() == GoalStatus.BUDGET_LIMITED) {
                    enqueueBudgetLimitContext(step, updated);
                }
            } catch (GoalOperationException staleOrTerminalGoal) {
                // Goal 在模型请求期间被替换或终结时，晚到用量不能污染新的目标。
                // 上层 Runtime 会记录安全的 accounting_failed 事件，不在这里记录正文。
                throw staleOrTerminalGoal;
            }
        });
    }

    /**
     * 以确定消息标识把预算提示注入当前活动 Turn 的下一个安全采样点。
     *
     * <p>Codex 在工具完成后的 Goal accounting 观察到预算边界并注入 contextual user
     * fragment。Infinity 在一次完整 sampling 记账后写入同一持久化 Inbox；最终响应收口
     * 会看到 pending input 并继续采样，因此不会提前结束。</p>
     */
    private void enqueueBudgetLimitContext(StepContextSnapshot step, ThreadGoal goal) {
        UUID messageId = UUID.nameUUIDFromBytes(
                ("goal-budget-limit:" + goal.goalId()).getBytes(StandardCharsets.UTF_8)
        );
        stateStore.tryEnqueueInputForActiveTask(
                messageId,
                step.turn().threadId(),
                step.turn().turnId(),
                step.turn().taskId(),
                dev.infinityagent.domain.turn.TurnInputKind.INTERNAL_CONTEXT,
                GoalContextFragments.budgetLimited(goal),
                false,
                clock.instant()
        );
    }
}
