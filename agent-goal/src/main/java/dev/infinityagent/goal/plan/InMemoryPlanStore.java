package dev.infinityagent.goal.plan;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 提供遵守 Plan revision CAS 语义的进程内实现。
 */
public final class InMemoryPlanStore implements PlanStore {
    private final Map<UUID, TaskPlan> plansByTask = new HashMap<>();
    private final Map<TaskPlan, TaskPlan> appliedSnapshots = new HashMap<>();

    /**
     * 在线程安全临界区读取当前计划。
     */
    @Override
    public synchronized Optional<TaskPlan> findByTaskId(UUID taskId) {
        Objects.requireNonNull(taskId, "taskId must not be null");
        return Optional.ofNullable(plansByTask.get(taskId));
    }

    /**
     * 在线程安全临界区校验旧 revision 并替换完整快照。
     */
    @Override
    public synchronized PlanWriteResult replace(TaskPlan plan, long expectedRevision) {
        Objects.requireNonNull(plan, "plan must not be null");
        if (expectedRevision < 0) {
            throw new IllegalArgumentException("expectedRevision must not be negative");
        }
        TaskPlan previous = appliedSnapshots.get(plan);
        if (previous != null) {
            return PlanWriteResult.applied(previous);
        }
        TaskPlan current = plansByTask.get(plan.taskId());
        long currentRevision = current == null ? 0 : current.revision();
        if (currentRevision != expectedRevision) {
            if (current == null) {
                throw new IllegalStateException("plan conflict without a current snapshot");
            }
            return PlanWriteResult.conflict(current);
        }
        plansByTask.put(plan.taskId(), plan);
        appliedSnapshots.put(plan, plan);
        return PlanWriteResult.applied(plan);
    }
}
