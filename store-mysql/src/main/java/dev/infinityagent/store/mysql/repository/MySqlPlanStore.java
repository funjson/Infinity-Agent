package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.goal.plan.PlanItem;
import dev.infinityagent.goal.plan.PlanItemStatus;
import dev.infinityagent.goal.plan.PlanStore;
import dev.infinityagent.goal.plan.PlanWriteResult;
import dev.infinityagent.goal.plan.PlanWriteStatus;
import dev.infinityagent.goal.plan.TaskPlan;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.rollout.model.StableRolloutPayload;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 使用 MySQL 原子实现 Task Plan 完整快照投影和 canonical Rollout 追加。
 *
 * <p>每次 update_plan 都写入完整步骤列表。事务采用 Task→Thread→Plan 锁顺序，并把
 * Rollout 事件、Thread head、Plan header 和有序 items 一起提交。Plan 只用于进度沟通，
 * 本 Store 不修改 Task、Turn 或 Thread 终态。</p>
 */
public final class MySqlPlanStore implements PlanStore {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(MySqlPlanStore.class);

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final MySqlGoalPlanRolloutWriter rolloutWriter;

    /**
     * 创建 Plan MySQL Store。
     *
     * @param jdbcTemplate JDBC 操作模板
     * @param transactionTemplate Spring 事务模板
     */
    public MySqlPlanStore(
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

    /** 查询 Task 当前完整计划快照。 */
    @Override
    public Optional<TaskPlan> findByTaskId(UUID taskId) {
        Objects.requireNonNull(taskId, "taskId 不能为空");
        TaskPlan plan = transactionTemplate.execute(
                status -> findPlan(taskId, false).orElse(null)
        );
        return Optional.ofNullable(plan);
    }

    /** 使用 expected revision CAS 替换 Plan header 和全部有序 items。 */
    @Override
    public PlanWriteResult replace(TaskPlan plan, long expectedRevision) {
        Objects.requireNonNull(plan, "plan 不能为空");
        if (expectedRevision < 0) {
            throw new IllegalArgumentException("expectedRevision 不能为负数");
        }
        PlanWriteResult result = transactionTemplate.execute(
                status -> replaceInTransaction(plan, expectedRevision)
        );
        if (result == null) {
            throw new IllegalStateException("Plan Store 事务返回空结果");
        }
        AgentLogContext context = AgentLogContext.task(
                plan.threadId(),
                plan.turnId(),
                plan.taskId()
        );
        String detail = "revision=" + plan.revision()
                + " itemCount=" + plan.items().size()
                + " outcome=" + result.status();
        if (result.status() == PlanWriteStatus.APPLIED) {
            LOGGER.info("infinity.agent.plan.updated", context, detail);
        } else {
            LOGGER.warn("infinity.agent.plan.write_conflict", context, detail);
        }
        return result;
    }

    /** 在 Task→Thread→Plan 锁顺序内执行完整快照替换。 */
    private PlanWriteResult replaceInTransaction(TaskPlan plan, long expectedRevision) {
        TaskBinding task = lockTask(plan.taskId());
        if (!task.threadId().equals(plan.threadId()) || !task.turnId().equals(plan.turnId())) {
            throw new IllegalStateException("Plan 与持久化 Task 的 Thread 或 Turn 归属不一致");
        }
        long head = rolloutWriter.lockEventLogHead(plan.threadId());
        Optional<TaskPlan> currentOptional = findPlan(plan.taskId(), true);
        StableRolloutPayload payload = GoalPlanRolloutPayloadCodec.planUpdated(plan);
        UUID eventId = GoalPlanRolloutPayloadCodec.planUpdatedEventId(plan, payload);

        Optional<MySqlGoalPlanRolloutWriter.PersistedStableEvent> existing =
                rolloutWriter.findStableEvent(eventId);
        if (existing.isPresent()) {
            if (!GoalPlanRolloutPayloadCodec.sameEvent(
                    existing.orElseThrow(),
                    plan.threadId(),
                    payload
            )) {
                throw new IllegalStateException("Plan update eventId 已绑定到其他事实");
            }
            return PlanWriteResult.applied(plan);
        }

        long currentRevision = currentOptional.map(TaskPlan::revision).orElse(0L);
        if (currentRevision != expectedRevision) {
            if (currentOptional.isEmpty()) {
                throw new IllegalStateException("Plan revision 冲突但当前投影不存在");
            }
            return PlanWriteResult.conflict(currentOptional.orElseThrow());
        }
        if (plan.revision() != Math.addExact(expectedRevision, 1)) {
            throw new IllegalArgumentException("Plan 新 revision 必须比 expectedRevision 大一");
        }
        if (currentOptional.isPresent()) {
            TaskPlan current = currentOptional.orElseThrow();
            if (!current.threadId().equals(plan.threadId()) || !current.turnId().equals(plan.turnId())) {
                throw new IllegalStateException("Plan 当前投影的 Thread 或 Turn 归属损坏");
            }
        }

        long rolloutSequence = rolloutWriter.append(
                plan.threadId(),
                head,
                eventId,
                plan.turnId(),
                plan.taskId(),
                task.attempt(),
                payload,
                plan.updatedAt()
        );
        if (currentOptional.isEmpty()) {
            insertPlanHeader(plan, rolloutSequence);
        } else {
            updatePlanHeader(plan, expectedRevision, rolloutSequence);
            deletePlanItems(plan.taskId());
        }
        insertPlanItems(plan);
        return PlanWriteResult.applied(plan);
    }

    /** 查询 Plan header 和有序 items；写事务通过 FOR UPDATE 锁定 header。 */
    private Optional<TaskPlan> findPlan(UUID taskId, boolean forUpdate) {
        String suffix = forUpdate ? " FOR UPDATE" : "";
        List<PlanHeader> headers = jdbcTemplate.query(
                """
                SELECT task_id, thread_id, turn_id, revision, explanation, updated_at
                FROM agent_task_plan WHERE task_id = ?
                """ + suffix,
                MySqlPlanStore::mapHeader,
                taskId.toString()
        );
        if (headers.size() > 1) {
            throw new IllegalStateException("Task 存在多条 Plan 当前投影");
        }
        if (headers.isEmpty()) {
            return Optional.empty();
        }
        PlanHeader header = headers.getFirst();
        List<PlanItem> items = jdbcTemplate.query(
                """
                SELECT step_text, item_status
                FROM agent_task_plan_item
                WHERE task_id = ?
                ORDER BY position_no
                """,
                (resultSet, rowNumber) -> new PlanItem(
                        resultSet.getString("step_text"),
                        PlanItemStatus.valueOf(resultSet.getString("item_status"))
                ),
                taskId.toString()
        );
        return Optional.of(new TaskPlan(
                header.threadId(),
                header.turnId(),
                header.taskId(),
                header.revision(),
                header.explanation(),
                items,
                header.updatedAt()
        ));
    }

    /** 按项目既有顺序锁定 Task，并读取不可变归属和当前 attempt。 */
    private TaskBinding lockTask(UUID taskId) {
        List<TaskBinding> rows = jdbcTemplate.query(
                """
                SELECT thread_id, turn_id, attempt
                FROM agent_task WHERE id = ? FOR UPDATE
                """,
                (resultSet, rowNumber) -> new TaskBinding(
                        UUID.fromString(resultSet.getString("thread_id")),
                        UUID.fromString(resultSet.getString("turn_id")),
                        resultSet.getInt("attempt")
                ),
                taskId.toString()
        );
        if (rows.size() != 1) {
            throw new IllegalArgumentException("Task 不存在");
        }
        return rows.getFirst();
    }

    /** 插入首次 Plan header。 */
    private void insertPlanHeader(TaskPlan plan, long rolloutSequence) {
        int inserted = jdbcTemplate.update(
                """
                INSERT INTO agent_task_plan(
                    task_id, thread_id, turn_id, revision, explanation,
                    last_rollout_sequence, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                plan.taskId().toString(),
                plan.threadId().toString(),
                plan.turnId().toString(),
                plan.revision(),
                plan.explanation(),
                rolloutSequence,
                Timestamp.from(plan.updatedAt())
        );
        requireSingleRow(inserted, "Plan insert projection");
    }

    /** 使用旧 revision CAS 更新 Plan header。 */
    private void updatePlanHeader(TaskPlan plan, long expectedRevision, long rolloutSequence) {
        int updated = jdbcTemplate.update(
                """
                UPDATE agent_task_plan
                SET revision = ?, explanation = ?, last_rollout_sequence = ?, updated_at = ?
                WHERE task_id = ? AND thread_id = ? AND turn_id = ? AND revision = ?
                """,
                plan.revision(),
                plan.explanation(),
                rolloutSequence,
                Timestamp.from(plan.updatedAt()),
                plan.taskId().toString(),
                plan.threadId().toString(),
                plan.turnId().toString(),
                expectedRevision
        );
        requireSingleRow(updated, "Plan update projection");
    }

    /** 删除旧完整快照中的全部步骤，随后由同一事务插入新列表。 */
    private void deletePlanItems(UUID taskId) {
        jdbcTemplate.update(
                "DELETE FROM agent_task_plan_item WHERE task_id = ?",
                taskId.toString()
        );
    }

    /** 按数组顺序插入新完整快照中的全部步骤。 */
    private void insertPlanItems(TaskPlan plan) {
        if (plan.items().isEmpty()) {
            return;
        }
        List<Object[]> batches = new ArrayList<>(plan.items().size());
        for (int index = 0; index < plan.items().size(); index++) {
            PlanItem item = plan.items().get(index);
            batches.add(new Object[]{
                    plan.taskId().toString(),
                    index,
                    item.step(),
                    item.status().name()
            });
        }
        int[] affected = jdbcTemplate.batchUpdate(
                "INSERT INTO agent_task_plan_item(task_id, position_no, step_text, item_status) "
                        + "VALUES (?, ?, ?, ?)",
                batches
        );
        if (affected.length != plan.items().size()) {
            throw new IllegalStateException("Plan item 批次写入数量不一致");
        }
        for (int rowCount : affected) {
            requireSingleRow(rowCount, "Plan item insert projection");
        }
    }

    /** 把 Plan header JDBC 行映射为不含 items 的内部对象。 */
    private static PlanHeader mapHeader(ResultSet resultSet, int rowNumber) throws SQLException {
        return new PlanHeader(
                UUID.fromString(resultSet.getString("task_id")),
                UUID.fromString(resultSet.getString("thread_id")),
                UUID.fromString(resultSet.getString("turn_id")),
                resultSet.getLong("revision"),
                resultSet.getString("explanation"),
                resultSet.getTimestamp("updated_at").toInstant()
        );
    }

    /** 校验投影写入精确影响一行。 */
    private static void requireSingleRow(int affected, String operation) {
        if (affected != 1) {
            throw new IllegalStateException(operation + " 必须精确影响一行");
        }
    }

    /** 保存 Task 行锁读取到的归属和 attempt fencing。 */
    private record TaskBinding(UUID threadId, UUID turnId, int attempt) {
    }

    /** 保存 Plan header，items 由独立有序查询装配。 */
    private record PlanHeader(
            UUID taskId,
            UUID threadId,
            UUID turnId,
            long revision,
            String explanation,
            java.time.Instant updatedAt
    ) {
    }
}
