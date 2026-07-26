package dev.infinityagent.goal.plan;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证 update_plan 完整快照、单一进行中步骤和 Task 归属不变量。
 */
class PlanServiceTest {
    private static final UUID THREAD_ID = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private static final UUID TURN_ID = UUID.fromString("30000000-0000-0000-0000-000000000002");
    private static final UUID TASK_ID = UUID.fromString("30000000-0000-0000-0000-000000000003");

    /**
     * 一个完整计划不能同时包含两个 IN_PROGRESS 步骤。
     */
    @Test
    void shouldRejectMultipleInProgressItems() {
        PlanService service = newService();
        List<PlanItem> invalidPlan = List.of(
                new PlanItem("步骤一", PlanItemStatus.IN_PROGRESS),
                new PlanItem("步骤二", PlanItemStatus.IN_PROGRESS)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> service.updatePlan(new UpdatePlanCommand(
                        THREAD_ID,
                        TURN_ID,
                        TASK_ID,
                        null,
                        invalidPlan
                ))
        );
    }

    /**
     * 每次 update_plan 替换全部步骤并推进 revision。
     */
    @Test
    void shouldReplaceWholePlanSnapshot() {
        PlanService service = newService();
        TaskPlan first = service.updatePlan(new UpdatePlanCommand(
                THREAD_ID,
                TURN_ID,
                TASK_ID,
                "建立计划",
                List.of(new PlanItem("步骤一", PlanItemStatus.IN_PROGRESS))
        ));

        TaskPlan second = service.updatePlan(new UpdatePlanCommand(
                THREAD_ID,
                TURN_ID,
                TASK_ID,
                "推进计划",
                List.of(
                        new PlanItem("步骤一", PlanItemStatus.COMPLETED),
                        new PlanItem("步骤二", PlanItemStatus.IN_PROGRESS)
                )
        ));

        assertEquals(1, first.revision());
        assertEquals(2, second.revision());
        assertEquals(2, second.items().size());
    }

    /**
     * 相同完整快照重复提交时保持当前 revision，避免无意义事件。
     */
    @Test
    void shouldKeepRevisionForIdenticalSnapshot() {
        PlanService service = newService();
        UpdatePlanCommand command = new UpdatePlanCommand(
                THREAD_ID,
                TURN_ID,
                TASK_ID,
                null,
                List.of(new PlanItem("步骤一", PlanItemStatus.PENDING))
        );
        TaskPlan first = service.updatePlan(command);
        TaskPlan second = service.updatePlan(command);

        assertSame(first, second);
        assertEquals(1, second.revision());
    }

    /**
     * 同一 taskId 不能跨 Turn 覆盖已有计划。
     */
    @Test
    void shouldRejectTaskOwnershipMismatch() {
        PlanService service = newService();
        service.updatePlan(new UpdatePlanCommand(
                THREAD_ID,
                TURN_ID,
                TASK_ID,
                null,
                List.of()
        ));

        PlanOperationException exception = assertThrows(
                PlanOperationException.class,
                () -> service.updatePlan(new UpdatePlanCommand(
                        THREAD_ID,
                        UUID.randomUUID(),
                        TASK_ID,
                        null,
                        List.of()
                ))
        );
        assertEquals(PlanErrorCode.PLAN_TASK_OWNERSHIP_MISMATCH, exception.errorCode());
    }

    /**
     * 创建使用固定时间的 Plan Service。
     */
    private static PlanService newService() {
        return new PlanService(
                new InMemoryPlanStore(),
                Clock.fixed(Instant.parse("2026-07-22T00:00:00Z"), ZoneOffset.UTC)
        );
    }
}
