package dev.infinityagent.goal.service;

import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.store.InMemoryGoalStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 Goal 创建、替换栅栏、状态约束和预算记账不变量。
 */
class GoalServiceTest {
    private static final UUID THREAD_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final Instant NOW = Instant.parse("2026-07-22T00:00:00Z");
    private static final List<UUID> GOAL_IDS = List.of(
            UUID.fromString("20000000-0000-0000-0000-000000000001"),
            UUID.fromString("20000000-0000-0000-0000-000000000002"),
            UUID.fromString("20000000-0000-0000-0000-000000000003")
    );

    /**
     * 未完成 Goal 不能覆盖，完成后创建应生成新的 goalId。
     */
    @Test
    void shouldOnlyReplaceCompletedGoal() {
        GoalService service = newService();
        ThreadGoal first = service.createGoal(new CreateGoalCommand(THREAD_ID, "第一个目标", null));

        GoalOperationException conflict = assertThrows(
                GoalOperationException.class,
                () -> service.createGoal(new CreateGoalCommand(THREAD_ID, "第二个目标", null))
        );
        assertEquals(GoalErrorCode.UNFINISHED_GOAL_EXISTS, conflict.errorCode());

        service.updateGoalFromModel(new UpdateGoalStatusCommand(
                THREAD_ID,
                first.fence(),
                GoalStatus.COMPLETE
        ));
        ThreadGoal replacement = service.createGoal(
                new CreateGoalCommand(THREAD_ID, "第二个目标", null)
        );
        assertNotEquals(first.goalId(), replacement.goalId());
        assertEquals(1, replacement.revision());
        assertEquals(GoalStatus.ACTIVE, replacement.status());
    }

    /**
     * 旧 revision 不能覆盖已经推进的 Goal 状态。
     */
    @Test
    void shouldRejectStaleGoalRevision() {
        GoalService service = newService();
        ThreadGoal initial = service.createGoal(new CreateGoalCommand(THREAD_ID, "目标", null));
        service.updateGoalFromModel(new UpdateGoalStatusCommand(
                THREAD_ID,
                initial.fence(),
                GoalStatus.BLOCKED
        ));

        GoalOperationException exception = assertThrows(
                GoalOperationException.class,
                () -> service.updateGoalFromModel(new UpdateGoalStatusCommand(
                        THREAD_ID,
                        initial.fence(),
                        GoalStatus.COMPLETE
                ))
        );
        assertEquals(GoalErrorCode.STALE_GOAL_REVISION, exception.errorCode());
    }

    /**
     * ACTIVE Goal 达到显式 Token 预算时转为 BUDGET_LIMITED。
     */
    @Test
    void shouldEnterBudgetLimitedWhenTokenBudgetReached() {
        GoalService service = newService();
        ThreadGoal initial = service.createGoal(new CreateGoalCommand(THREAD_ID, "目标", 100L));

        ThreadGoal updated = service.recordUsage(new RecordGoalUsageCommand(
                UUID.fromString("40000000-0000-0000-0000-000000000001"),
                THREAD_ID,
                initial.goalId(),
                100,
                3
        ));

        assertEquals(100, updated.tokensUsed());
        assertEquals(3, updated.timeUsedSeconds());
        assertEquals(GoalStatus.BUDGET_LIMITED, updated.status());
    }

    /**
     * Continuation 查询只返回 ACTIVE Goal，不通过目标正文推断是否恢复。
     */
    @Test
    void shouldOnlyListActiveGoalsForContinuation() {
        InMemoryGoalStore store = new InMemoryGoalStore();
        AtomicInteger index = new AtomicInteger();
        GoalService service = new GoalService(
                store,
                Clock.fixed(NOW, ZoneOffset.UTC),
                () -> GOAL_IDS.get(index.getAndIncrement())
        );
        ThreadGoal goal = service.createGoal(
                new CreateGoalCommand(THREAD_ID, "无需关键词的长期目标", null)
        );
        assertEquals(List.of(goal), store.listContinuableGoals());

        service.updateGoalFromControlPlane(new UpdateGoalStatusCommand(
                THREAD_ID,
                goal.fence(),
                GoalStatus.PAUSED
        ));
        assertTrue(store.listContinuableGoals().isEmpty());
    }

    /**
     * PAUSED、BLOCKED、USAGE_LIMITED 和 COMPLETE Goal 拒绝新的晚到用量。
     */
    @Test
    void shouldRejectUsageForNonActiveGoal() {
        GoalService service = newService();
        ThreadGoal goal = service.createGoal(
                new CreateGoalCommand(THREAD_ID, "长期目标", null)
        );
        ThreadGoal blocked = service.updateGoalFromModel(new UpdateGoalStatusCommand(
                THREAD_ID,
                goal.fence(),
                GoalStatus.BLOCKED
        ));

        GoalOperationException exception = assertThrows(
                GoalOperationException.class,
                () -> service.recordUsage(new RecordGoalUsageCommand(
                        UUID.fromString("40000000-0000-0000-0000-000000000002"),
                        THREAD_ID,
                        blocked.goalId(),
                        10,
                        1
                ))
        );
        assertEquals(GoalErrorCode.STALE_GOAL_REVISION, exception.errorCode());
        assertEquals(0, service.getGoal(THREAD_ID).orElseThrow().tokensUsed());
    }

    /**
     * 相同 usage eventId 重试必须返回首次结果，不能重复累计 Token 或时间。
     */
    @Test
    void shouldApplyGoalUsageEventOnlyOnce() {
        GoalService service = newService();
        ThreadGoal goal = service.createGoal(
                new CreateGoalCommand(THREAD_ID, "长期目标", null)
        );
        UUID eventId = UUID.fromString("40000000-0000-0000-0000-000000000003");
        RecordGoalUsageCommand command = new RecordGoalUsageCommand(
                eventId,
                THREAD_ID,
                goal.goalId(),
                10,
                1
        );

        ThreadGoal first = service.recordUsage(command);
        ThreadGoal repeated = service.recordUsage(command);

        assertEquals(first, repeated);
        assertEquals(10, service.getGoal(THREAD_ID).orElseThrow().tokensUsed());
        assertEquals(1, service.getGoal(THREAD_ID).orElseThrow().timeUsedSeconds());
    }

    /**
     * Turn Error 应按采样时 goalId 幂等停止同一 Goal，并允许同 Goal objective revision 推进。
     */
    @Test
    void shouldStopSampledGoalAfterTerminalTurnError() {
        GoalService service = newService();
        ThreadGoal created = service.createGoal(
                new CreateGoalCommand(THREAD_ID, "原目标", null)
        );
        service.updateGoalFromControlPlane(new UpdateGoalFromControlPlaneCommand(
                THREAD_ID,
                created.fence(),
                Optional.of("更新后的目标"),
                Optional.empty(),
                Optional.empty()
        ));
        UUID eventId = UUID.fromString("50000000-0000-0000-0000-000000000001");
        StopGoalAfterTurnErrorCommand command = new StopGoalAfterTurnErrorCommand(
                THREAD_ID,
                eventId,
                created.goalId(),
                GoalStatus.BLOCKED
        );

        ThreadGoal stopped = service.stopAfterTurnError(command);
        ThreadGoal repeated = service.stopAfterTurnError(command);

        assertEquals(GoalStatus.BLOCKED, stopped.status());
        assertEquals("更新后的目标", stopped.objective());
        assertEquals(stopped, repeated);
    }

    /**
     * 旧 Turn Error 不能停止完成后替换出的新 Goal。
     */
    @Test
    void shouldRejectTurnErrorForReplacedGoal() {
        GoalService service = newService();
        ThreadGoal first = service.createGoal(new CreateGoalCommand(THREAD_ID, "第一个目标", null));
        service.updateGoalFromModel(new UpdateGoalStatusCommand(
                THREAD_ID,
                first.fence(),
                GoalStatus.COMPLETE
        ));
        ThreadGoal replacement = service.createGoal(
                new CreateGoalCommand(THREAD_ID, "第二个目标", null)
        );

        GoalOperationException conflict = assertThrows(
                GoalOperationException.class,
                () -> service.stopAfterTurnError(new StopGoalAfterTurnErrorCommand(
                        THREAD_ID,
                        UUID.fromString("50000000-0000-0000-0000-000000000002"),
                        first.goalId(),
                        GoalStatus.BLOCKED
                ))
        );

        assertEquals(GoalErrorCode.STALE_GOAL_REVISION, conflict.errorCode());
        assertEquals(replacement, service.getGoal(THREAD_ID).orElseThrow());
    }

    /**
     * 控制面部分更新应保留 Goal 身份和累计用量，只推进 revision 并替换显式字段。
     */
    @Test
    void shouldPatchExistingGoalWithoutReplacingIdentity() {
        GoalService service = newService();
        ThreadGoal created = service.createGoal(
                new CreateGoalCommand(THREAD_ID, "原目标", null)
        );
        ThreadGoal accounted = service.recordUsage(new RecordGoalUsageCommand(
                UUID.fromString("40000000-0000-0000-0000-000000000004"),
                THREAD_ID,
                created.goalId(),
                25,
                2
        ));
        UpdateGoalFromControlPlaneCommand command = new UpdateGoalFromControlPlaneCommand(
                THREAD_ID,
                accounted.fence(),
                Optional.of("  新目标  "),
                Optional.of(GoalStatus.PAUSED),
                Optional.of(500L)
        );

        ThreadGoal updated = service.updateGoalFromControlPlane(command);
        ThreadGoal repeated = service.updateGoalFromControlPlane(command);

        assertEquals(created.goalId(), updated.goalId());
        assertEquals(accounted.revision() + 1, updated.revision());
        assertEquals("新目标", updated.objective());
        assertEquals(GoalStatus.PAUSED, updated.status());
        assertEquals(500L, updated.tokenBudget());
        assertEquals(accounted.tokensUsed(), updated.tokensUsed());
        assertEquals(accounted.timeUsedSeconds(), updated.timeUsedSeconds());
        assertEquals(updated, repeated);
    }

    /**
     * 控制面部分更新在 Goal 不存在时必须返回稳定错误，不能隐式创建目标。
     */
    @Test
    void shouldNotCreateGoalFromControlPlaneUpdate() {
        GoalService service = newService();

        GoalOperationException exception = assertThrows(
                GoalOperationException.class,
                () -> service.updateGoalFromControlPlane(new UpdateGoalFromControlPlaneCommand(
                        THREAD_ID,
                        new GoalRevisionFence(GOAL_IDS.getFirst(), 1),
                        Optional.of("不能隐式创建"),
                        Optional.empty(),
                        Optional.empty()
                ))
        );

        assertEquals(GoalErrorCode.GOAL_NOT_FOUND, exception.errorCode());
        assertTrue(service.getGoal(THREAD_ID).isEmpty());
    }

    /**
     * 空控制面 Patch 没有可持久化事实，必须在进入 Store 前拒绝。
     */
    @Test
    void shouldRejectEmptyControlPlaneUpdate() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new UpdateGoalFromControlPlaneCommand(
                        THREAD_ID,
                        new GoalRevisionFence(GOAL_IDS.getFirst(), 1),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty()
                )
        );
    }

    /**
     * 创建使用固定时间和确定性 Goal 标识的服务。
     */
    private static GoalService newService() {
        AtomicInteger index = new AtomicInteger();
        return new GoalService(
                new InMemoryGoalStore(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                () -> GOAL_IDS.get(index.getAndIncrement())
        );
    }
}
