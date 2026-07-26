package dev.infinityagent.goal.store;

import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 提供遵守 Goal Store 原子语义的进程内实现。
 *
 * <p>该实现用于纯 Java 测试和单进程嵌入场景；生产多实例部署必须使用数据库条件写入，
 * 不能依赖 JVM 锁。</p>
 */
public final class InMemoryGoalStore implements GoalStore {
    private final Map<UUID, ThreadGoal> goalsByThread = new HashMap<>();
    private final Map<UUID, ThreadGoal> creationEvents = new HashMap<>();
    private final Map<StatusEvent, ThreadGoal> statusEvents = new HashMap<>();
    private final Map<ControlPlaneUpdateEvent, ThreadGoal> controlPlaneUpdateEvents = new HashMap<>();
    private final Map<UUID, UsageEvent> usageEvents = new HashMap<>();
    private final Map<UUID, TurnErrorEvent> turnErrorEvents = new HashMap<>();
    private final Set<ClearEvent> clearEvents = new HashSet<>();

    /**
     * 在线程安全临界区读取当前 Goal。
     */
    @Override
    public synchronized Optional<ThreadGoal> findByThreadId(UUID threadId) {
        Objects.requireNonNull(threadId, "threadId must not be null");
        return Optional.ofNullable(goalsByThread.get(threadId));
    }

    /** 按更新时间和 Thread 标识稳定列出全部 ACTIVE Goal。 */
    @Override
    public synchronized List<ThreadGoal> listContinuableGoals() {
        return goalsByThread.values().stream()
                .filter(goal -> goal.status() == GoalStatus.ACTIVE)
                .sorted(java.util.Comparator
                        .comparing(ThreadGoal::updatedAt)
                        .thenComparing(goal -> goal.threadId().toString()))
                .toList();
    }

    /**
     * 原子创建新 Goal，或在旧 Goal 完成后替换为新的 goalId。
     */
    @Override
    public synchronized GoalWriteResult createOrReplaceCompleted(ThreadGoal goal) {
        Objects.requireNonNull(goal, "goal must not be null");
        ThreadGoal previousCreation = creationEvents.get(goal.goalId());
        if (previousCreation != null) {
            if (!previousCreation.equals(goal)) {
                throw new IllegalStateException("goalId has already been used by another create fact");
            }
            return GoalWriteResult.applied(previousCreation);
        }
        ThreadGoal current = goalsByThread.get(goal.threadId());
        if (current != null && current.status() != GoalStatus.COMPLETE) {
            return GoalWriteResult.conflict(current);
        }
        goalsByThread.put(goal.threadId(), goal);
        creationEvents.put(goal.goalId(), goal);
        return GoalWriteResult.applied(goal);
    }

    /**
     * 在同一 JVM 临界区校验身份和 revision 后更新状态。
     */
    @Override
    public synchronized GoalWriteResult updateStatus(
            UUID threadId,
            GoalRevisionFence expectedFence,
            GoalStatus newStatus,
            Instant now
    ) {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(expectedFence, "expectedFence must not be null");
        Objects.requireNonNull(newStatus, "newStatus must not be null");
        Objects.requireNonNull(now, "now must not be null");
        StatusEvent event = new StatusEvent(threadId, expectedFence, newStatus);
        ThreadGoal previous = statusEvents.get(event);
        if (previous != null) {
            return GoalWriteResult.applied(previous);
        }
        ThreadGoal current = goalsByThread.get(threadId);
        if (current == null) {
            return GoalWriteResult.notFound();
        }
        if (!matches(current, expectedFence)) {
            return GoalWriteResult.conflict(current);
        }
        ThreadGoal updated = current.changeStatus(newStatus, now);
        goalsByThread.put(threadId, updated);
        if (updated != current) {
            statusEvents.put(event, updated);
        }
        return GoalWriteResult.applied(updated);
    }

    /**
     * 在同一 JVM 临界区内以 goalId + revision CAS 应用控制面部分更新。
     */
    @Override
    public synchronized GoalWriteResult updateFromControlPlane(
            UUID threadId,
            GoalRevisionFence expectedFence,
            Optional<String> objective,
            Optional<GoalStatus> status,
            Optional<Long> tokenBudget,
            Instant now
    ) {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(expectedFence, "expectedFence must not be null");
        Objects.requireNonNull(objective, "objective must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(tokenBudget, "tokenBudget must not be null");
        Objects.requireNonNull(now, "now must not be null");

        Optional<String> normalizedObjective = objective.map(InMemoryGoalStore::normalizeObjective);
        tokenBudget.ifPresent(value -> {
            if (value < 1) {
                throw new IllegalArgumentException("tokenBudget must be positive when present");
            }
        });
        if (normalizedObjective.isEmpty() && status.isEmpty() && tokenBudget.isEmpty()) {
            throw new IllegalArgumentException("goal update must contain at least one field");
        }
        ControlPlaneUpdateEvent event = new ControlPlaneUpdateEvent(
                threadId,
                expectedFence,
                normalizedObjective,
                status,
                tokenBudget
        );
        ThreadGoal previous = controlPlaneUpdateEvents.get(event);
        if (previous != null) {
            return GoalWriteResult.applied(previous);
        }
        ThreadGoal current = goalsByThread.get(threadId);
        if (current == null) {
            return GoalWriteResult.notFound();
        }
        if (!matches(current, expectedFence)) {
            return GoalWriteResult.conflict(current);
        }
        ThreadGoal updated = current.updateFromControlPlane(
                normalizedObjective,
                status,
                tokenBudget,
                now
        );
        goalsByThread.put(threadId, updated);
        controlPlaneUpdateEvents.put(event, updated);
        return GoalWriteResult.applied(updated);
    }

    /**
     * 在同一 JVM 临界区校验 goalId 后累加使用量，避免并发记账丢失。
     */
    @Override
    public synchronized GoalWriteResult addUsage(
            UUID threadId,
            UUID eventId,
            UUID expectedGoalId,
            long tokenDelta,
            long timeDeltaSeconds,
            Instant now
    ) {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(expectedGoalId, "expectedGoalId must not be null");
        Objects.requireNonNull(now, "now must not be null");
        UsageEvent previous = usageEvents.get(eventId);
        if (previous != null) {
            if (!previous.matches(threadId, expectedGoalId, tokenDelta, timeDeltaSeconds)) {
                throw new IllegalStateException("eventId has already been used by another goal usage fact");
            }
            return GoalWriteResult.applied(previous.resultingGoal());
        }
        ThreadGoal current = goalsByThread.get(threadId);
        if (current == null) {
            return GoalWriteResult.notFound();
        }
        if (!current.goalId().equals(expectedGoalId)) {
            return GoalWriteResult.conflict(current);
        }
        if (current.status() != GoalStatus.ACTIVE
                && current.status() != GoalStatus.BUDGET_LIMITED) {
            // Codex 只对当前活动目标记账；暂停、阻塞、配额受限或完成后的晚到用量
            // 不能继续推进 Goal revision，也不能污染下一次目标替换的预算裁决。
            return GoalWriteResult.conflict(current);
        }
        ThreadGoal updated = current.addUsage(tokenDelta, timeDeltaSeconds, now);
        goalsByThread.put(threadId, updated);
        usageEvents.put(
                eventId,
                new UsageEvent(threadId, expectedGoalId, tokenDelta, timeDeltaSeconds, updated)
        );
        return GoalWriteResult.applied(updated);
    }

    /** 在单 JVM 临界区按采样时 Goal 身份幂等应用 Turn Error 终止状态。 */
    @Override
    public synchronized GoalWriteResult stopAfterTurnError(
            UUID threadId,
            UUID eventId,
            UUID expectedGoalId,
            GoalStatus newStatus,
            Instant now
    ) {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(expectedGoalId, "expectedGoalId must not be null");
        Objects.requireNonNull(newStatus, "newStatus must not be null");
        Objects.requireNonNull(now, "now must not be null");
        requireTurnErrorStatus(newStatus);

        TurnErrorEvent previous = turnErrorEvents.get(eventId);
        if (previous != null) {
            if (!previous.matches(threadId, expectedGoalId, newStatus)) {
                throw new IllegalStateException("eventId has already been used by another turn error fact");
            }
            return GoalWriteResult.applied(previous.resultingGoal());
        }
        ThreadGoal current = goalsByThread.get(threadId);
        if (current == null) {
            return GoalWriteResult.notFound();
        }
        if (!current.goalId().equals(expectedGoalId) || !canStop(current.status(), newStatus)) {
            return GoalWriteResult.conflict(current);
        }
        ThreadGoal updated = current.changeStatus(newStatus, now);
        goalsByThread.put(threadId, updated);
        turnErrorEvents.put(
                eventId,
                new TurnErrorEvent(threadId, expectedGoalId, newStatus, updated)
        );
        return GoalWriteResult.applied(updated);
    }

    /**
     * 在同一 JVM 临界区校验身份和 revision 后移除当前 Goal。
     */
    @Override
    public synchronized GoalWriteResult clear(
            UUID threadId,
            GoalRevisionFence expectedFence,
            Instant now
    ) {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(expectedFence, "expectedFence must not be null");
        Objects.requireNonNull(now, "now must not be null");
        ClearEvent event = new ClearEvent(threadId, expectedFence);
        if (clearEvents.contains(event)) {
            return GoalWriteResult.cleared();
        }
        ThreadGoal current = goalsByThread.get(threadId);
        if (current == null) {
            return GoalWriteResult.notFound();
        }
        if (!matches(current, expectedFence)) {
            return GoalWriteResult.conflict(current);
        }
        goalsByThread.remove(threadId);
        clearEvents.add(event);
        return GoalWriteResult.cleared();
    }

    /**
     * 判断当前 Goal 是否与调用方捕获的身份和 revision 完全一致。
     */
    private static boolean matches(ThreadGoal goal, GoalRevisionFence fence) {
        return goal.goalId().equals(fence.goalId()) && goal.revision() == fence.revision();
    }

    /** 校验 Turn Error 只能写入 Codex Goal 生命周期允许的两个停止状态。 */
    private static void requireTurnErrorStatus(GoalStatus status) {
        if (status != GoalStatus.BLOCKED && status != GoalStatus.USAGE_LIMITED) {
            throw new IllegalArgumentException("Turn Error 状态必须是 BLOCKED 或 USAGE_LIMITED");
        }
    }

    /** 判断当前状态是否允许由终止性 Turn Error 停止。 */
    private static boolean canStop(GoalStatus current, GoalStatus target) {
        return current == GoalStatus.ACTIVE
                || (current == GoalStatus.BUDGET_LIMITED && target == GoalStatus.USAGE_LIMITED);
    }

    /** 规范化控制面目标正文，使幂等事件键与领域快照使用相同文本。 */
    private static String normalizeObjective(String value) {
        Objects.requireNonNull(value, "objective value must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("objective must not be blank");
        }
        return normalized;
    }

    /** 保存已提交使用量事实的输入与精确返回快照，用于跨调用幂等重试。 */
    private record UsageEvent(
            UUID threadId,
            UUID goalId,
            long tokenDelta,
            long timeDeltaSeconds,
            ThreadGoal resultingGoal
    ) {

        /** 判断重复 eventId 是否携带与首次调用完全相同的业务参数。 */
        private boolean matches(
                UUID candidateThreadId,
                UUID candidateGoalId,
                long candidateTokenDelta,
                long candidateTimeDeltaSeconds
        ) {
            return threadId.equals(candidateThreadId)
                    && goalId.equals(candidateGoalId)
                    && tokenDelta == candidateTokenDelta
                    && timeDeltaSeconds == candidateTimeDeltaSeconds;
        }
    }

    /** 保存终止性 Turn Error 的输入和精确 Goal 结果。 */
    private record TurnErrorEvent(
            UUID threadId,
            UUID goalId,
            GoalStatus status,
            ThreadGoal resultingGoal
    ) {
        /** 判断重复事件是否仍表达同一个 Turn Error 事实。 */
        private boolean matches(UUID candidateThreadId, UUID candidateGoalId, GoalStatus candidateStatus) {
            return threadId.equals(candidateThreadId)
                    && goalId.equals(candidateGoalId)
                    && status == candidateStatus;
        }
    }

    /** 保存状态更新的确定性幂等键。 */
    private record StatusEvent(
            UUID threadId,
            GoalRevisionFence fence,
            GoalStatus newStatus
    ) {
    }

    /** 保存已有 Goal 控制面部分更新的确定性幂等键。 */
    private record ControlPlaneUpdateEvent(
            UUID threadId,
            GoalRevisionFence fence,
            Optional<String> objective,
            Optional<GoalStatus> status,
            Optional<Long> tokenBudget
    ) {
    }

    /** 保存 Goal 清除的确定性幂等键。 */
    private record ClearEvent(UUID threadId, GoalRevisionFence fence) {
    }
}
