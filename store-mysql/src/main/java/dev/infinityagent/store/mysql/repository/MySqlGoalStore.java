package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.store.GoalStore;
import dev.infinityagent.goal.store.GoalWriteResult;
import dev.infinityagent.goal.store.GoalWriteStatus;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.rollout.model.StableRolloutPayload;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 使用 MySQL 原子实现 Thread Goal 当前投影和 canonical Rollout 事实追加。
 *
 * <p>每个写方法都先锁 Thread Rollout head，再锁 Goal 投影；事件追加、projection CAS 与
 * head 推进处于同一 InnoDB 事务。`goalId + revision` 是 Infinity 多 JVM 适配的旧执行者
 * fencing。模型状态工具保持 Codex 的受限更新语义；控制面已有 Goal 更新则支持省略字段保持
 * 不变，并由 Infinity CAS 拒绝旧客户端覆盖。</p>
 */
public final class MySqlGoalStore implements GoalStore {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(MySqlGoalStore.class);

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final MySqlGoalPlanRolloutWriter rolloutWriter;

    /**
     * 创建 Goal MySQL Store。
     *
     * @param jdbcTemplate JDBC 操作模板
     * @param transactionTemplate Spring 事务模板
     */
    public MySqlGoalStore(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate
    ) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate 不能为空");
        this.transactionTemplate = Objects.requireNonNull(
                transactionTemplate,
                "transactionTemplate 不能为空"
        );
        this.rolloutWriter = new MySqlGoalPlanRolloutWriter(jdbcTemplate);
    }

    /** 查询 Thread 当前 Goal 投影。 */
    @Override
    public Optional<ThreadGoal> findByThreadId(UUID threadId) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        return findGoal(threadId, false);
    }

    /** 按更新时间和 Thread 标识稳定列出应用启动后可继续调度的 ACTIVE Goal。 */
    @Override
    public List<ThreadGoal> listContinuableGoals() {
        return jdbcTemplate.query(
                """
                SELECT goal_id, thread_id, revision, objective, goal_status,
                       token_budget, tokens_used, time_used_seconds,
                       created_at, updated_at
                FROM agent_thread_goal
                WHERE goal_status = 'ACTIVE'
                ORDER BY updated_at, thread_id
                """,
                MySqlGoalStore::mapGoal
        );
    }

    /** 原子创建 Goal，或仅在旧 Goal COMPLETE 时用新 goalId 替换。 */
    @Override
    public GoalWriteResult createOrReplaceCompleted(ThreadGoal goal) {
        Objects.requireNonNull(goal, "goal 不能为空");
        GoalWriteResult result = transactionTemplate.execute(status -> createInTransaction(goal));
        GoalWriteResult committed = requireTransactionResult(result);
        logResult(
                "infinity.agent.goal.created",
                goal.threadId(),
                committed,
                "goalId=" + goal.goalId() + " revision=" + goal.revision()
        );
        return committed;
    }

    /** 使用 goalId + revision CAS 原子更新 Goal 状态。 */
    @Override
    public GoalWriteResult updateStatus(
            UUID threadId,
            GoalRevisionFence expectedFence,
            GoalStatus newStatus,
            Instant now
    ) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(expectedFence, "expectedFence 不能为空");
        Objects.requireNonNull(newStatus, "newStatus 不能为空");
        Objects.requireNonNull(now, "now 不能为空");
        GoalWriteResult result = transactionTemplate.execute(
                status -> updateStatusInTransaction(threadId, expectedFence, newStatus, now)
        );
        GoalWriteResult committed = requireTransactionResult(result);
        logResult(
                "infinity.agent.goal.status_updated",
                threadId,
                committed,
                "goalId=" + expectedFence.goalId() + " status=" + newStatus
        );
        return committed;
    }

    /**
     * 使用 goalId + revision CAS 原子更新已有 Goal 的可选控制面字段。
     */
    @Override
    public GoalWriteResult updateFromControlPlane(
            UUID threadId,
            GoalRevisionFence expectedFence,
            Optional<String> objective,
            Optional<GoalStatus> status,
            Optional<Long> tokenBudget,
            Instant now
    ) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(expectedFence, "expectedFence 不能为空");
        Objects.requireNonNull(objective, "objective 不能为空");
        Objects.requireNonNull(status, "status 不能为空");
        Objects.requireNonNull(tokenBudget, "tokenBudget 不能为空");
        Objects.requireNonNull(now, "now 不能为空");

        Optional<String> normalizedObjective = objective.map(MySqlGoalStore::normalizeObjective);
        tokenBudget.ifPresent(value -> {
            if (value < 1) {
                throw new IllegalArgumentException("Goal Token 预算必须为正数");
            }
        });
        if (normalizedObjective.isEmpty() && status.isEmpty() && tokenBudget.isEmpty()) {
            throw new IllegalArgumentException("Goal 控制面更新至少需要一个字段");
        }

        GoalWriteResult result = transactionTemplate.execute(
                transaction -> updateFromControlPlaneInTransaction(
                        threadId,
                        expectedFence,
                        normalizedObjective,
                        status,
                        tokenBudget,
                        now
                )
        );
        GoalWriteResult committed = requireTransactionResult(result);
        logResult(
                "infinity.agent.goal.control_plane_updated",
                threadId,
                committed,
                "goalId=" + expectedFence.goalId()
                        + " objectiveUpdated=" + normalizedObjective.isPresent()
                        + " statusUpdated=" + status.isPresent()
                        + " tokenBudgetUpdated=" + tokenBudget.isPresent()
        );
        return committed;
    }

    /** 使用稳定 eventId 幂等并按 goalId 原子累加 Token 和运行时间。 */
    @Override
    public GoalWriteResult addUsage(
            UUID threadId,
            UUID eventId,
            UUID expectedGoalId,
            long tokenDelta,
            long timeDeltaSeconds,
            Instant now
    ) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(eventId, "eventId 不能为空");
        Objects.requireNonNull(expectedGoalId, "expectedGoalId 不能为空");
        Objects.requireNonNull(now, "now 不能为空");
        if (tokenDelta < 0 || timeDeltaSeconds < 0) {
            throw new IllegalArgumentException("Goal 使用量增量不能为负数");
        }
        GoalWriteResult result = transactionTemplate.execute(
                status -> addUsageInTransaction(
                        threadId,
                        eventId,
                        expectedGoalId,
                        tokenDelta,
                        timeDeltaSeconds,
                        now
                )
        );
        GoalWriteResult committed = requireTransactionResult(result);
        logResult(
                "infinity.agent.goal.usage_recorded",
                threadId,
                committed,
                "goalId=" + expectedGoalId + " tokenDelta=" + tokenDelta
                        + " timeDeltaSeconds=" + timeDeltaSeconds
        );
        return committed;
    }

    /** 按采样时 Goal 身份幂等提交终止性 Turn Error 状态。 */
    @Override
    public GoalWriteResult stopAfterTurnError(
            UUID threadId,
            UUID eventId,
            UUID expectedGoalId,
            GoalStatus newStatus,
            Instant now
    ) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(eventId, "eventId 不能为空");
        Objects.requireNonNull(expectedGoalId, "expectedGoalId 不能为空");
        Objects.requireNonNull(newStatus, "newStatus 不能为空");
        Objects.requireNonNull(now, "now 不能为空");
        requireTurnErrorStatus(newStatus);
        GoalWriteResult result = transactionTemplate.execute(
                transaction -> stopAfterTurnErrorInTransaction(
                        threadId,
                        eventId,
                        expectedGoalId,
                        newStatus,
                        now
                )
        );
        GoalWriteResult committed = requireTransactionResult(result);
        logResult(
                "infinity.agent.goal.turn_error_stopped",
                threadId,
                committed,
                "goalId=" + expectedGoalId + " status=" + newStatus
        );
        return committed;
    }

    /** 使用 goalId + revision CAS 原子清除 Goal 投影并保留 canonical 事实。 */
    @Override
    public GoalWriteResult clear(
            UUID threadId,
            GoalRevisionFence expectedFence,
            Instant now
    ) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(expectedFence, "expectedFence 不能为空");
        Objects.requireNonNull(now, "now 不能为空");
        GoalWriteResult result = transactionTemplate.execute(
                status -> clearInTransaction(threadId, expectedFence, now)
        );
        GoalWriteResult committed = requireTransactionResult(result);
        logResult(
                "infinity.agent.goal.cleared",
                threadId,
                committed,
                "goalId=" + expectedFence.goalId() + " revision=" + expectedFence.revision()
        );
        return committed;
    }

    /** 在 Thread→Goal 行锁顺序内创建或替换完整投影。 */
    private GoalWriteResult createInTransaction(ThreadGoal goal) {
        long head = rolloutWriter.lockEventLogHead(goal.threadId());
        Optional<ThreadGoal> current = findGoal(goal.threadId(), true);
        StableRolloutPayload payload = GoalPlanRolloutPayloadCodec.goalCreated(goal);
        UUID eventId = GoalPlanRolloutPayloadCodec.goalCreatedEventId(goal.goalId());
        Optional<MySqlGoalPlanRolloutWriter.PersistedStableEvent> existing =
                rolloutWriter.findStableEvent(eventId);
        if (existing.isPresent()) {
            if (!GoalPlanRolloutPayloadCodec.sameEvent(existing.orElseThrow(), goal.threadId(), payload)) {
                throw new IllegalStateException("Goal 创建 eventId 已绑定到其他事实");
            }
            return GoalWriteResult.applied(goal);
        }
        if (current.isPresent() && current.orElseThrow().status() != GoalStatus.COMPLETE) {
            return GoalWriteResult.conflict(current.orElseThrow());
        }

        long rolloutSequence = rolloutWriter.append(
                goal.threadId(),
                head,
                eventId,
                null,
                null,
                0,
                payload,
                goal.createdAt()
        );
        if (current.isEmpty()) {
            insertGoal(goal, rolloutSequence);
        } else {
            replaceCompletedGoal(current.orElseThrow(), goal, rolloutSequence);
        }
        return GoalWriteResult.applied(goal);
    }

    /** 在 Thread→Goal 行锁顺序内执行状态 CAS 和事件追加。 */
    private GoalWriteResult updateStatusInTransaction(
            UUID threadId,
            GoalRevisionFence expectedFence,
            GoalStatus newStatus,
            Instant now
    ) {
        long head = rolloutWriter.lockEventLogHead(threadId);
        UUID eventId = GoalPlanRolloutPayloadCodec.goalStatusEventId(expectedFence, newStatus);
        Optional<MySqlGoalPlanRolloutWriter.PersistedStableEvent> existing =
                rolloutWriter.findStableEvent(eventId);
        if (existing.isPresent()) {
            MySqlGoalPlanRolloutWriter.PersistedStableEvent event = existing.orElseThrow();
            ThreadGoal historical = GoalPlanRolloutPayloadCodec.decodeGoalSnapshot(
                    event.payload(),
                    GoalPlanRolloutPayloadCodec.GOAL_STATUS_UPDATED
            );
            if (!event.threadId().equals(threadId)
                    || !historical.goalId().equals(expectedFence.goalId())
                    || historical.revision() != Math.addExact(expectedFence.revision(), 1)
                    || historical.status() != newStatus) {
                throw new IllegalStateException("Goal 状态 eventId 已绑定到其他事实");
            }
            return GoalWriteResult.applied(historical);
        }

        Optional<ThreadGoal> currentOptional = findGoal(threadId, true);
        if (currentOptional.isEmpty()) {
            return GoalWriteResult.notFound();
        }
        ThreadGoal current = currentOptional.orElseThrow();
        if (!matches(current, expectedFence)) {
            return GoalWriteResult.conflict(current);
        }
        ThreadGoal updated = current.changeStatus(newStatus, now);
        if (updated == current) {
            return GoalWriteResult.applied(current);
        }
        StableRolloutPayload payload = GoalPlanRolloutPayloadCodec.goalStatusUpdated(updated);
        long rolloutSequence = rolloutWriter.append(
                threadId,
                head,
                eventId,
                null,
                null,
                0,
                payload,
                now
        );
        updateGoalProjection(current, updated, rolloutSequence);
        return GoalWriteResult.applied(updated);
    }

    /**
     * 在 Thread→Goal 行锁顺序内应用控制面部分更新，并将 canonical 事实与投影一同提交。
     */
    private GoalWriteResult updateFromControlPlaneInTransaction(
            UUID threadId,
            GoalRevisionFence expectedFence,
            Optional<String> objective,
            Optional<GoalStatus> status,
            Optional<Long> tokenBudget,
            Instant now
    ) {
        long head = rolloutWriter.lockEventLogHead(threadId);
        UUID eventId = GoalPlanRolloutPayloadCodec.goalControlPlaneUpdateEventId(
                expectedFence,
                objective,
                status,
                tokenBudget
        );
        Optional<MySqlGoalPlanRolloutWriter.PersistedStableEvent> existing =
                rolloutWriter.findStableEvent(eventId);
        if (existing.isPresent()) {
            MySqlGoalPlanRolloutWriter.PersistedStableEvent event = existing.orElseThrow();
            GoalPlanRolloutPayloadCodec.GoalControlPlaneUpdateFact fact =
                    GoalPlanRolloutPayloadCodec.decodeGoalControlPlaneUpdate(event.payload());
            ThreadGoal historical = fact.resultingGoal();
            if (!event.threadId().equals(threadId)
                    || !fact.matches(objective, status, tokenBudget)
                    || !historical.goalId().equals(expectedFence.goalId())
                    || historical.revision() != Math.addExact(expectedFence.revision(), 1)) {
                throw new IllegalStateException("Goal control-plane eventId 已绑定到其他事实");
            }
            return GoalWriteResult.applied(historical);
        }

        Optional<ThreadGoal> currentOptional = findGoal(threadId, true);
        if (currentOptional.isEmpty()) {
            // thread/goal/set 在 Codex 可以承担创建；Infinity 把创建和更新拆成两个明确入口，
            // 因此控制面 Patch 在无 Goal 时失败关闭，不能由数据库适配层隐式创建。
            return GoalWriteResult.notFound();
        }
        ThreadGoal current = currentOptional.orElseThrow();
        if (!matches(current, expectedFence)) {
            return GoalWriteResult.conflict(current);
        }
        ThreadGoal updated = current.updateFromControlPlane(
                objective,
                status,
                tokenBudget,
                now
        );
        StableRolloutPayload payload = GoalPlanRolloutPayloadCodec.goalControlPlaneUpdated(
                objective,
                status,
                tokenBudget,
                updated
        );
        long rolloutSequence = rolloutWriter.append(
                threadId,
                head,
                eventId,
                null,
                null,
                0,
                payload,
                now
        );
        updateGoalProjection(current, updated, rolloutSequence);
        return GoalWriteResult.applied(updated);
    }

    /** 在 Thread→Goal 行锁顺序内幂等累加使用量并返回首次提交的精确结果。 */
    private GoalWriteResult addUsageInTransaction(
            UUID threadId,
            UUID eventId,
            UUID expectedGoalId,
            long tokenDelta,
            long timeDeltaSeconds,
            Instant now
    ) {
        long head = rolloutWriter.lockEventLogHead(threadId);
        Optional<MySqlGoalPlanRolloutWriter.PersistedStableEvent> existing =
                rolloutWriter.findStableEvent(eventId);
        if (existing.isPresent()) {
            MySqlGoalPlanRolloutWriter.PersistedStableEvent event = existing.orElseThrow();
            GoalPlanRolloutPayloadCodec.GoalUsageFact fact =
                    GoalPlanRolloutPayloadCodec.decodeGoalUsage(event.payload());
            if (!event.threadId().equals(threadId)
                    || !fact.matches(expectedGoalId, tokenDelta, timeDeltaSeconds)) {
                throw new IllegalStateException("Goal usage eventId 已绑定到其他事实");
            }
            return GoalWriteResult.applied(fact.resultingGoal());
        }

        Optional<ThreadGoal> currentOptional = findGoal(threadId, true);
        if (currentOptional.isEmpty()) {
            return GoalWriteResult.notFound();
        }
        ThreadGoal current = currentOptional.orElseThrow();
        if (!current.goalId().equals(expectedGoalId)) {
            return GoalWriteResult.conflict(current);
        }
        if (current.status() != GoalStatus.ACTIVE
                && current.status() != GoalStatus.BUDGET_LIMITED) {
            // 只允许当前活动或已经触达显式预算的 Goal 完成在途记账。
            // PAUSED/BLOCKED/USAGE_LIMITED/COMPLETE 的新 usage 一律拒绝，避免晚到模型结果
            // 推进终态 Goal revision，或在目标替换前制造不可解释的累计值。
            return GoalWriteResult.conflict(current);
        }
        ThreadGoal updated = current.addUsage(tokenDelta, timeDeltaSeconds, now);
        StableRolloutPayload payload = GoalPlanRolloutPayloadCodec.goalUsageRecorded(
                expectedGoalId,
                tokenDelta,
                timeDeltaSeconds,
                updated
        );
        long rolloutSequence = rolloutWriter.append(
                threadId,
                head,
                eventId,
                null,
                null,
                0,
                payload,
                now
        );
        updateGoalProjection(current, updated, rolloutSequence);
        return GoalWriteResult.applied(updated);
    }

    /**
     * 在 Thread→Goal 行锁顺序内按 goalId 应用终止性 Turn Error。
     *
     * <p>同一 Goal 的 objective revision 可以在 Turn 运行期间更新，因此这里只绑定采样时
     * goalId；新 Goal 使用不同身份，旧 Turn Error 无法覆盖。</p>
     */
    private GoalWriteResult stopAfterTurnErrorInTransaction(
            UUID threadId,
            UUID eventId,
            UUID expectedGoalId,
            GoalStatus newStatus,
            Instant now
    ) {
        long head = rolloutWriter.lockEventLogHead(threadId);
        Optional<MySqlGoalPlanRolloutWriter.PersistedStableEvent> existing =
                rolloutWriter.findStableEvent(eventId);
        if (existing.isPresent()) {
            MySqlGoalPlanRolloutWriter.PersistedStableEvent event = existing.orElseThrow();
            ThreadGoal historical = GoalPlanRolloutPayloadCodec.decodeGoalSnapshot(
                    event.payload(),
                    GoalPlanRolloutPayloadCodec.GOAL_STATUS_UPDATED
            );
            if (!event.threadId().equals(threadId)
                    || !historical.goalId().equals(expectedGoalId)
                    || historical.status() != newStatus) {
                throw new IllegalStateException("Turn Error eventId 已绑定到其他 Goal 事实");
            }
            return GoalWriteResult.applied(historical);
        }

        Optional<ThreadGoal> currentOptional = findGoal(threadId, true);
        if (currentOptional.isEmpty()) {
            return GoalWriteResult.notFound();
        }
        ThreadGoal current = currentOptional.orElseThrow();
        if (!current.goalId().equals(expectedGoalId)
                || !canStopAfterTurnError(current.status(), newStatus)) {
            return GoalWriteResult.conflict(current);
        }
        ThreadGoal updated = current.changeStatus(newStatus, now);
        long rolloutSequence = rolloutWriter.append(
                threadId,
                head,
                eventId,
                null,
                null,
                0,
                GoalPlanRolloutPayloadCodec.goalStatusUpdated(updated),
                now
        );
        updateGoalProjection(current, updated, rolloutSequence);
        return GoalWriteResult.applied(updated);
    }

    /** 校验 Turn Error 只能写入 Codex Goal 生命周期允许的停止状态。 */
    private static void requireTurnErrorStatus(GoalStatus status) {
        if (status != GoalStatus.BLOCKED && status != GoalStatus.USAGE_LIMITED) {
            throw new IllegalArgumentException("Turn Error 状态必须是 BLOCKED 或 USAGE_LIMITED");
        }
    }

    /** 判断当前 Goal 是否仍允许由该终止错误停止。 */
    private static boolean canStopAfterTurnError(GoalStatus current, GoalStatus target) {
        return current == GoalStatus.ACTIVE
                || (current == GoalStatus.BUDGET_LIMITED && target == GoalStatus.USAGE_LIMITED);
    }

    /** 在 Thread→Goal 行锁顺序内 CAS 清除投影，并允许已提交请求幂等返回。 */
    private GoalWriteResult clearInTransaction(
            UUID threadId,
            GoalRevisionFence expectedFence,
            Instant now
    ) {
        long head = rolloutWriter.lockEventLogHead(threadId);
        UUID eventId = GoalPlanRolloutPayloadCodec.goalClearedEventId(expectedFence);
        StableRolloutPayload payload = GoalPlanRolloutPayloadCodec.goalCleared(threadId, expectedFence);
        Optional<MySqlGoalPlanRolloutWriter.PersistedStableEvent> existing =
                rolloutWriter.findStableEvent(eventId);
        if (existing.isPresent()) {
            if (!GoalPlanRolloutPayloadCodec.sameEvent(existing.orElseThrow(), threadId, payload)) {
                throw new IllegalStateException("Goal clear eventId 已绑定到其他事实");
            }
            return GoalWriteResult.cleared();
        }

        Optional<ThreadGoal> currentOptional = findGoal(threadId, true);
        if (currentOptional.isEmpty()) {
            return GoalWriteResult.notFound();
        }
        ThreadGoal current = currentOptional.orElseThrow();
        if (!matches(current, expectedFence)) {
            return GoalWriteResult.conflict(current);
        }
        long rolloutSequence = rolloutWriter.append(
                threadId,
                head,
                eventId,
                null,
                null,
                0,
                payload,
                now
        );
        int deleted = jdbcTemplate.update(
                "DELETE FROM agent_thread_goal WHERE thread_id = ? AND goal_id = ? "
                        + "AND revision = ? AND last_rollout_sequence < ?",
                threadId.toString(),
                expectedFence.goalId().toString(),
                expectedFence.revision(),
                rolloutSequence
        );
        requireSingleRow(deleted, "Goal clear projection");
        return GoalWriteResult.cleared();
    }

    /** 查询 Goal 投影；写事务通过 FOR UPDATE 保持 Thread→Goal 锁顺序。 */
    private Optional<ThreadGoal> findGoal(UUID threadId, boolean forUpdate) {
        String suffix = forUpdate ? " FOR UPDATE" : "";
        List<ThreadGoal> rows = jdbcTemplate.query(
                """
                SELECT goal_id, thread_id, revision, objective, goal_status,
                       token_budget, tokens_used, time_used_seconds,
                       created_at, updated_at
                FROM agent_thread_goal WHERE thread_id = ?
                """ + suffix,
                MySqlGoalStore::mapGoal,
                threadId.toString()
        );
        if (rows.size() > 1) {
            throw new IllegalStateException("Thread 存在多条 Goal 当前投影");
        }
        return rows.stream().findFirst();
    }

    /** 插入首个 Goal 当前投影。 */
    private void insertGoal(ThreadGoal goal, long rolloutSequence) {
        int inserted = jdbcTemplate.update(
                """
                INSERT INTO agent_thread_goal(
                    thread_id, goal_id, revision, objective, goal_status,
                    token_budget, tokens_used, time_used_seconds,
                    last_rollout_sequence, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                goal.threadId().toString(),
                goal.goalId().toString(),
                goal.revision(),
                goal.objective(),
                goal.status().name(),
                goal.tokenBudget(),
                goal.tokensUsed(),
                goal.timeUsedSeconds(),
                rolloutSequence,
                Timestamp.from(goal.createdAt()),
                Timestamp.from(goal.updatedAt())
        );
        requireSingleRow(inserted, "Goal insert projection");
    }

    /** 仅在旧 COMPLETE Goal 身份和 revision 仍匹配时替换当前投影。 */
    private void replaceCompletedGoal(ThreadGoal current, ThreadGoal replacement, long rolloutSequence) {
        int updated = jdbcTemplate.update(
                """
                UPDATE agent_thread_goal
                SET goal_id = ?, revision = ?, objective = ?, goal_status = ?,
                    token_budget = ?, tokens_used = ?, time_used_seconds = ?,
                    last_rollout_sequence = ?, created_at = ?, updated_at = ?
                WHERE thread_id = ? AND goal_id = ? AND revision = ? AND goal_status = 'COMPLETE'
                """,
                replacement.goalId().toString(),
                replacement.revision(),
                replacement.objective(),
                replacement.status().name(),
                replacement.tokenBudget(),
                replacement.tokensUsed(),
                replacement.timeUsedSeconds(),
                rolloutSequence,
                Timestamp.from(replacement.createdAt()),
                Timestamp.from(replacement.updatedAt()),
                replacement.threadId().toString(),
                current.goalId().toString(),
                current.revision()
        );
        requireSingleRow(updated, "Goal replace projection");
    }

    /** 使用旧 Goal 身份与 revision CAS 更新完整当前投影。 */
    private void updateGoalProjection(ThreadGoal current, ThreadGoal updated, long rolloutSequence) {
        int affected = jdbcTemplate.update(
                """
                UPDATE agent_thread_goal
                SET revision = ?, objective = ?, goal_status = ?, token_budget = ?,
                    tokens_used = ?, time_used_seconds = ?,
                    last_rollout_sequence = ?, updated_at = ?
                WHERE thread_id = ? AND goal_id = ? AND revision = ?
                """,
                updated.revision(),
                updated.objective(),
                updated.status().name(),
                updated.tokenBudget(),
                updated.tokensUsed(),
                updated.timeUsedSeconds(),
                rolloutSequence,
                Timestamp.from(updated.updatedAt()),
                updated.threadId().toString(),
                current.goalId().toString(),
                current.revision()
        );
        requireSingleRow(affected, "Goal update projection");
    }

    /** 把 JDBC 行转换为不可变 ThreadGoal。 */
    private static ThreadGoal mapGoal(ResultSet resultSet, int rowNumber) throws SQLException {
        long tokenBudgetValue = resultSet.getLong("token_budget");
        Long tokenBudget = resultSet.wasNull() ? null : tokenBudgetValue;
        return new ThreadGoal(
                UUID.fromString(resultSet.getString("goal_id")),
                UUID.fromString(resultSet.getString("thread_id")),
                resultSet.getLong("revision"),
                resultSet.getString("objective"),
                GoalStatus.valueOf(resultSet.getString("goal_status")),
                tokenBudget,
                resultSet.getLong("tokens_used"),
                resultSet.getLong("time_used_seconds"),
                resultSet.getTimestamp("created_at").toInstant(),
                resultSet.getTimestamp("updated_at").toInstant()
        );
    }

    /** 判断当前 Goal 是否与调用方栅栏完全一致。 */
    private static boolean matches(ThreadGoal goal, GoalRevisionFence fence) {
        return goal.goalId().equals(fence.goalId()) && goal.revision() == fence.revision();
    }

    /** 规范化控制面目标正文，使稳定事件键、canonical 载荷与查询投影保持一致。 */
    private static String normalizeObjective(String value) {
        Objects.requireNonNull(value, "objective value 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Goal objective 不能为空白文本");
        }
        return normalized;
    }

    /** 校验事务模板没有返回空结果。 */
    private static GoalWriteResult requireTransactionResult(GoalWriteResult result) {
        if (result == null) {
            throw new IllegalStateException("Goal Store 事务返回空结果");
        }
        return result;
    }

    /** 校验投影写入精确影响一行。 */
    private static void requireSingleRow(int affected, String operation) {
        if (affected != 1) {
            throw new IllegalStateException(operation + " 必须精确影响一行");
        }
    }

    /**
     * 在事务完成后记录不含目标正文的安全结果；冲突和不存在使用 WARN 便于恢复诊断。
     */
    private static void logResult(
            String event,
            UUID threadId,
            GoalWriteResult result,
            String safeDetail
    ) {
        String detail = safeDetail + " outcome=" + result.status();
        if (result.status() == GoalWriteStatus.APPLIED) {
            LOGGER.info(event, AgentLogContext.thread(threadId), detail);
        } else {
            LOGGER.warn("infinity.agent.goal.write_conflict", AgentLogContext.thread(threadId), detail);
        }
    }
}
