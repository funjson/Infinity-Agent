package dev.infinityagent.controlplane.goal;

import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.service.GoalOperationException;
import dev.infinityagent.goal.service.GoalService;
import dev.infinityagent.goal.service.StopGoalAfterTurnErrorCommand;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.api.RunTurnResult;
import dev.infinityagent.runtime.harness.TurnErrorKind;
import dev.infinityagent.runtime.harness.TurnErrorListener;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.store.AgentStateStore;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 把 Runtime 的终止性 Turn Error 映射为 Codex Goal 停止状态。
 *
 * <p>监听器从最后一次真实模型 Step 的持久化 World State 读取采样时 goalId，不能在错误发生后
 * 直接选择后来创建的新 Goal。Goal Store 使用稳定 eventId 原子应用 BLOCKED 或
 * USAGE_LIMITED，重复通知不会推进两次 revision。</p>
 */
public final class GoalTurnErrorListener implements TurnErrorListener {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(
            GoalTurnErrorListener.class
    );

    private final GoalService goalService;
    private final AgentStateStore stateStore;
    private final JsonMapper jsonMapper;

    /**
     * 创建 Goal Turn Error 生命周期适配器。
     *
     * @param goalService Goal 应用服务
     * @param stateStore Task、ERROR Item 与 Step World State 存储
     * @param jsonMapper Spring Boot 4 提供的 Jackson 3 映射器
     */
    public GoalTurnErrorListener(
            GoalService goalService,
            AgentStateStore stateStore,
            JsonMapper jsonMapper
    ) {
        this.goalService = Objects.requireNonNull(goalService, "goalService 不能为空");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
    }

    /** 在错误终态提交后停止该 Turn 实际绑定的活动 Goal。 */
    @Override
    public void onTurnError(AgentTask task, RunTurnResult result, TurnErrorKind errorKind) {
        Objects.requireNonNull(task, "task 不能为空");
        Objects.requireNonNull(result, "result 不能为空");
        Objects.requireNonNull(errorKind, "errorKind 不能为空");
        if (!task.id().equals(result.taskId()) || result.taskStatus() != TaskStatus.FAILED) {
            throw new IllegalArgumentException("Turn Error Listener 只接受同一 Task 的 FAILED 终态");
        }

        // 回调参数只是一条进程内通知，进程可能在 Task 终态提交后、回调前崩溃。这里重新读取
        // 持久化事实，使正常回调和启动恢复共用同一条幂等对账路径。
        reconcileLatestFailedTurn(task.threadId());
    }

    /**
     * 根据 Thread 最近 Task、终态 ERROR Item 和最后 Step Goal fence 对账 Goal 状态。
     *
     * <p>该扫描是 Infinity 为多 JVM/MySQL 部署增加的恢复适配；Codex 的对应语义由
     * {@code on_turn_error} 生命周期回调直接触发。只有最近 Task 为 FAILED 且具备持久化 ERROR
     * 与 Goal fence 时才会写入，避免旧 Turn、普通完成或首 Step 前失败污染当前 Goal。</p>
     *
     * @param threadId 待对账 Thread
     * @return 对账后 Goal 已不再是该失败 Turn 对应的 ACTIVE Goal 时返回 {@code true}；缺少确定事实时返回
     *         {@code false}
     */
    public GoalTurnErrorReconciliation reconcileLatestFailedTurn(UUID threadId) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        AgentTask latestTask = stateStore.findLatestTaskForThread(threadId).orElse(null);
        if (latestTask == null || latestTask.status() != TaskStatus.FAILED) {
            return GoalTurnErrorReconciliation.NOT_APPLICABLE;
        }

        AgentItem failureItem = latestTerminalError(latestTask).orElse(null);
        Optional<GoalRevisionFence> sampledFence = latestSampledGoalFence(latestTask.id());
        if (failureItem == null || sampledFence.isEmpty()) {
            // 未持久化稳定错误码或未进入首个 Goal 感知 Step 时，系统无法证明错误属于哪个 Goal。
            // 宁可跳过 continuation 的纠偏，也不能根据当前 Goal 反向猜测旧 Turn 身份。
            LOGGER.info(
                    "infinity.agent.goal.turn_error_reconcile_skipped",
                    AgentLogContext.thread(threadId),
                    "taskId=" + latestTask.id()
                            + " reason=" + (failureItem == null ? "ERROR_ITEM_MISSING" : "GOAL_FENCE_MISSING")
            );
            return GoalTurnErrorReconciliation.INDETERMINATE;
        }

        String errorCode = stableErrorCode(failureItem);
        GoalStatus target = "MODEL_USAGE_LIMIT_EXCEEDED".equals(errorCode)
                ? GoalStatus.USAGE_LIMITED : GoalStatus.BLOCKED;
        UUID eventId = UUID.nameUUIDFromBytes((
                "goal-turn-error-item:" + failureItem.publicId()
        ).getBytes(StandardCharsets.UTF_8));
        try {
            goalService.stopAfterTurnError(new StopGoalAfterTurnErrorCommand(
                    latestTask.threadId(),
                    eventId,
                    sampledFence.orElseThrow().goalId(),
                    target
            ));
            return GoalTurnErrorReconciliation.STOPPED;
        } catch (GoalOperationException staleOrInactiveGoal) {
            // Goal 已清除、替换、暂停或由用户完成时，以当前控制面事实为准。该竞争不是
            // Harness 失败，也不能再次启动 continuation。
            LOGGER.info(
                    "infinity.agent.goal.turn_error_skipped",
                    AgentLogContext.thread(latestTask.threadId()),
                    "taskId=" + latestTask.id() + " reason=" + staleOrInactiveGoal.errorCode().name()
            );
            ThreadGoal current = goalService.getGoal(threadId).orElse(null);
            if (current == null || current.status() != GoalStatus.ACTIVE) {
                return GoalTurnErrorReconciliation.STOPPED;
            }
            if (!current.goalId().equals(sampledFence.orElseThrow().goalId())) {
                return GoalTurnErrorReconciliation.NOT_APPLICABLE;
            }
            // 同一 Goal 仍为 ACTIVE 却无法提交停止事实时，不能把冲突解释成“可以继续”。
            return GoalTurnErrorReconciliation.INDETERMINATE;
        }
    }

    /** 返回最近失败 Task 最后提交的终态 ERROR Item。 */
    private Optional<AgentItem> latestTerminalError(AgentTask task) {
        return stateStore.listItems(task.threadId()).stream()
                .filter(item -> task.id().equals(item.taskId()))
                .filter(item -> item.type() == AgentItemType.ERROR)
                .max(Comparator.comparingLong(AgentItem::sequence));
    }

    /**
     * 从 Runtime 生成的安全 ERROR JSON 中读取稳定错误码。
     *
     * <p>载荷损坏属于持久化契约破坏，必须阻止 continuation，而不能降级猜测为普通错误。</p>
     */
    private String stableErrorCode(AgentItem failureItem) {
        try {
            JsonNode root = jsonMapper.readTree(failureItem.payload());
            JsonNode code = root == null ? null : root.get("code");
            if (code == null || !code.isString() || code.stringValue().isBlank()) {
                throw new IllegalStateException("终态 ERROR Item 缺少稳定 code");
            }
            return code.stringValue();
        } catch (JacksonException invalidPayload) {
            throw new IllegalStateException("终态 ERROR Item 载荷无法解析", invalidPayload);
        }
    }

    /** 从任务最后一个已固定 Step 的完整世界状态中恢复 Goal 身份。 */
    private Optional<GoalRevisionFence> latestSampledGoalFence(UUID taskId) {
        return stateStore.listSteps(taskId).stream()
                .max(Comparator.comparingInt(AgentStep::sequence))
                .flatMap(step -> stateStore.findWorldStateSnapshot(step.id()))
                .map(snapshot -> snapshot.section(GoalWorldStateProvider.SECTION_ID))
                .filter(Objects::nonNull)
                .map(WorldStateSectionSnapshot::comparisonState)
                .map(WorldStateGoalRevisionFenceResolver::parse);
    }
}
