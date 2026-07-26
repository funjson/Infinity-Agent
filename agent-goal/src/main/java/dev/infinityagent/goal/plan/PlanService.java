package dev.infinityagent.goal.plan;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 编排 update_plan 的完整快照校验和条件替换。
 *
 * <p>该服务不读取 Task 生命周期，也不根据计划状态结束任务；Task 完成仍由 Harness 和
 * 模型循环决定。</p>
 */
public final class PlanService {
    private final PlanStore planStore;
    private final Clock clock;

    /**
     * 创建使用系统 UTC 时钟的 Plan Service。
     *
     * @param planStore Plan 持久化端口
     */
    public PlanService(PlanStore planStore) {
        this(planStore, Clock.systemUTC());
    }

    /**
     * 创建可注入时间来源的 Plan Service。
     *
     * @param planStore Plan 持久化端口
     * @param clock UTC 时间来源
     */
    public PlanService(PlanStore planStore, Clock clock) {
        this.planStore = Objects.requireNonNull(planStore, "planStore must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * 查询 Task 最近计划快照。
     *
     * @param taskId Task 标识
     * @return 当前计划；尚未更新计划时为空
     */
    public Optional<TaskPlan> getPlan(UUID taskId) {
        return planStore.findByTaskId(Objects.requireNonNull(taskId, "taskId must not be null"));
    }

    /**
     * 使用调用参数中的全部步骤替换当前计划快照。
     *
     * <p>Service 先读取当前 revision，再以 CAS 写入；如果并发 update_plan 抢先推进 revision，
     * 本次调用返回可见冲突而不是覆盖较新的计划。</p>
     *
     * @param command 完整计划更新命令
     * @return 写入后的完整计划
     */
    public TaskPlan updatePlan(UpdatePlanCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        Optional<TaskPlan> currentOptional = planStore.findByTaskId(command.taskId());
        if (currentOptional.isPresent()) {
            TaskPlan current = currentOptional.orElseThrow();
            ensureSameOwner(current, command);
            TaskPlan replacement = current.replace(command.explanation(), command.items(), clock.instant());
            if (replacement == current) {
                return current;
            }
            return requireApplied(planStore.replace(replacement, current.revision()));
        }

        Instant now = clock.instant();
        TaskPlan firstPlan = TaskPlan.create(
                command.threadId(),
                command.turnId(),
                command.taskId(),
                command.explanation(),
                command.items(),
                now
        );
        return requireApplied(planStore.replace(firstPlan, 0));
    }

    /**
     * 防止同一个 taskId 被另一个 Thread 或 Turn 接管后覆盖已有计划。
     */
    private static void ensureSameOwner(TaskPlan current, UpdatePlanCommand command) {
        if (!current.threadId().equals(command.threadId()) || !current.turnId().equals(command.turnId())) {
            throw new PlanOperationException(
                    PlanErrorCode.PLAN_TASK_OWNERSHIP_MISMATCH,
                    "Task 的计划归属与当前 Thread 或 Turn 不一致"
            );
        }
    }

    /**
     * 提取成功写入后的计划，并把 CAS 冲突转为模型可见错误。
     */
    private static TaskPlan requireApplied(PlanWriteResult result) {
        if (result.status() == PlanWriteStatus.CONFLICT) {
            throw new PlanOperationException(
                    PlanErrorCode.STALE_PLAN_REVISION,
                    "计划已被其他执行者更新，请基于最新快照重试"
            );
        }
        return result.currentPlan().orElseThrow(
                () -> new IllegalStateException("plan store returned an invalid applied result")
        );
    }
}
