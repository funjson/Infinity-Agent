package dev.infinityagent.controlplane.goal;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.model.TaskModelSnapshot;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.service.CreateGoalCommand;
import dev.infinityagent.goal.service.GoalService;
import dev.infinityagent.goal.service.UpdateGoalStatusCommand;
import dev.infinityagent.goal.store.InMemoryGoalStore;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.runtime.store.AgentStateStore;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证 Turn Error Goal 对账只依赖持久化终态事实，并能在回调丢失后幂等恢复。
 */
class GoalTurnErrorListenerTest {
    private static final Instant NOW = Instant.parse("2026-07-22T00:00:00Z");
    private static final UUID THREAD_ID = UUID.fromString(
            "71000000-0000-0000-0000-000000000001"
    );
    private static final List<UUID> GOAL_IDS = List.of(
            UUID.fromString("72000000-0000-0000-0000-000000000001"),
            UUID.fromString("72000000-0000-0000-0000-000000000002")
    );

    /**
     * 启动扫描应从 ERROR Item 的结构化 code 恢复 USAGE_LIMITED，并保持重复扫描幂等。
     */
    @Test
    void shouldReconcileUsageLimitFromPersistedErrorItem() {
        InMemoryGoalStore goalStore = new InMemoryGoalStore();
        GoalService goalService = goalService(goalStore);
        ThreadGoal goal = goalService.createGoal(
                new CreateGoalCommand(THREAD_ID, "完成长期任务", null)
        );
        AgentTask failedTask = failedTask();
        AgentStateStore stateStore = stateStore(
                failedTask,
                errorItem(failedTask, "MODEL_USAGE_LIMIT_EXCEEDED"),
                goal
        );
        GoalTurnErrorListener listener = listener(goalService, stateStore);

        assertEquals(
                GoalTurnErrorReconciliation.STOPPED,
                listener.reconcileLatestFailedTurn(THREAD_ID)
        );
        assertEquals(
                GoalTurnErrorReconciliation.STOPPED,
                listener.reconcileLatestFailedTurn(THREAD_ID)
        );
        assertEquals(
                GoalStatus.USAGE_LIMITED,
                goalService.getGoal(THREAD_ID).orElseThrow().status()
        );
        assertEquals(2, goalService.getGoal(THREAD_ID).orElseThrow().revision());
    }

    /**
     * 旧 Turn 的 Goal fence 不得把完成后新建的 Goal 标记为 BLOCKED。
     */
    @Test
    void shouldNotStopReplacementGoalFromOldTurnFence() {
        InMemoryGoalStore goalStore = new InMemoryGoalStore();
        GoalService goalService = goalService(goalStore);
        ThreadGoal oldGoal = goalService.createGoal(
                new CreateGoalCommand(THREAD_ID, "旧目标", null)
        );
        goalService.updateGoalFromModel(new UpdateGoalStatusCommand(
                THREAD_ID,
                oldGoal.fence(),
                GoalStatus.COMPLETE
        ));
        ThreadGoal replacement = goalService.createGoal(
                new CreateGoalCommand(THREAD_ID, "新目标", null)
        );
        AgentTask failedTask = failedTask();
        GoalTurnErrorListener listener = listener(
                goalService,
                stateStore(failedTask, errorItem(failedTask, "AGENT_RUNTIME_FAILURE"), oldGoal)
        );

        assertEquals(
                GoalTurnErrorReconciliation.NOT_APPLICABLE,
                listener.reconcileLatestFailedTurn(THREAD_ID)
        );
        ThreadGoal current = goalService.getGoal(THREAD_ID).orElseThrow();
        assertEquals(replacement.goalId(), current.goalId());
        assertEquals(GoalStatus.ACTIVE, current.status());
    }

    /**
     * 首个 Goal 感知 Step 之前失败时不能根据当前 Goal 猜测归属。
     */
    @Test
    void shouldNotGuessGoalWithoutPersistedStepFence() {
        InMemoryGoalStore goalStore = new InMemoryGoalStore();
        GoalService goalService = goalService(goalStore);
        goalService.createGoal(new CreateGoalCommand(THREAD_ID, "保持活动", null));
        AgentTask failedTask = failedTask();
        AgentStateStore stateStore = mock(AgentStateStore.class);
        when(stateStore.findLatestTaskForThread(THREAD_ID)).thenReturn(Optional.of(failedTask));
        when(stateStore.listItems(THREAD_ID)).thenReturn(List.of(
                errorItem(failedTask, "AGENT_RUNTIME_FAILURE")
        ));
        when(stateStore.listSteps(failedTask.id())).thenReturn(List.of());

        assertEquals(
                GoalTurnErrorReconciliation.INDETERMINATE,
                listener(goalService, stateStore).reconcileLatestFailedTurn(THREAD_ID)
        );
        assertEquals(GoalStatus.ACTIVE, goalService.getGoal(THREAD_ID).orElseThrow().status());
    }

    /** 创建使用确定时间与 Goal ID 序列的服务。 */
    private static GoalService goalService(InMemoryGoalStore store) {
        AtomicInteger nextGoal = new AtomicInteger();
        return new GoalService(
                store,
                Clock.fixed(NOW, ZoneOffset.UTC),
                () -> GOAL_IDS.get(nextGoal.getAndIncrement())
        );
    }

    /** 创建绑定测试依赖的生命周期对账器。 */
    private static GoalTurnErrorListener listener(
            GoalService goalService,
            AgentStateStore stateStore
    ) {
        return new GoalTurnErrorListener(
                goalService,
                stateStore,
                JsonMapper.builder().build()
        );
    }

    /** 创建一个已提交 FAILED 终态的普通任务。 */
    private static AgentTask failedTask() {
        TaskModelSnapshot modelSnapshot = new TaskModelSnapshot(
                new ModelRef("fake", "deterministic"),
                "FAKE",
                "测试基础指令",
                true,
                false,
                false,
                false,
                "profile-v1",
                "route-v1"
        );
        return AgentTask.regular(
                UUID.fromString("73000000-0000-0000-0000-000000000001"),
                THREAD_ID,
                UUID.fromString("74000000-0000-0000-0000-000000000001"),
                modelSnapshot,
                10,
                1024,
                false,
                "configuration-v1",
                NOW
        ).withStatus(TaskStatus.FAILED, NOW.plusSeconds(1));
    }

    /** 创建 Runtime 已持久化的安全 ERROR Item。 */
    private static AgentItem errorItem(AgentTask task, String code) {
        return new AgentItem(
                12,
                UUID.fromString("75000000-0000-0000-0000-000000000001"),
                task.threadId(),
                task.turnId(),
                task.id(),
                null,
                AgentItemType.ERROR,
                "{\"code\":\"" + code + "\",\"message\":\"safe\"}",
                NOW.plusSeconds(1)
        );
    }

    /** 创建返回最近失败任务、终态错误与最后 Step Goal fence 的 Runtime Store 替身。 */
    private static AgentStateStore stateStore(
            AgentTask failedTask,
            AgentItem errorItem,
            ThreadGoal sampledGoal
    ) {
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentStep step = new AgentStep(
                UUID.fromString("76000000-0000-0000-0000-000000000001"),
                failedTask.id(),
                1,
                failedTask.attempt(),
                StepStatus.FAILED,
                "snapshot-v1",
                "tools-v1",
                "world-v1",
                "workspace-v1",
                NOW,
                NOW.plusSeconds(1)
        );
        WorldStateSnapshot snapshot = WorldStateSnapshot.create(
                "workspace-v1",
                List.of(WorldStateSectionSnapshot.create(
                        GoalWorldStateProvider.SECTION_ID,
                        GoalWorldStateProvider.comparisonState(sampledGoal),
                        "测试 Goal 上下文"
                ))
        );
        when(stateStore.findLatestTaskForThread(THREAD_ID)).thenReturn(Optional.of(failedTask));
        when(stateStore.listItems(THREAD_ID)).thenReturn(List.of(errorItem));
        when(stateStore.listSteps(failedTask.id())).thenReturn(List.of(step));
        when(stateStore.findWorldStateSnapshot(step.id())).thenReturn(Optional.of(snapshot));
        return stateStore;
    }
}
