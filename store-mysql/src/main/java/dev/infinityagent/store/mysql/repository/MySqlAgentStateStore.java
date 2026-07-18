package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.task.QueuedInput;
import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.task.TaskKind;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.tool.ToolExecutionRecord;
import dev.infinityagent.domain.tool.ToolExecutionStatus;
import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.cancellation.ToolAbortSummary;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 使用 MySQL InnoDB 实现 Runtime 状态、租约、工具账本和输入队列。
 */
public final class MySqlAgentStateStore implements AgentStateStore {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(MySqlAgentStateStore.class);

    private static final RowMapper<AgentThread> THREAD_MAPPER = (rs, rowNum) -> new AgentThread(
            uuid(rs, "id"),
            new ModelRef(rs.getString("provider_id"), rs.getString("model_id")),
            new WorkspaceRef(
                    rs.getString("workspace_id"),
                    rs.getString("working_directory")
            ),
            ThreadStatus.valueOf(rs.getString("status")),
            rs.getLong("version"),
            instant(rs, "created_at"),
            instant(rs, "updated_at")
    );
    private static final RowMapper<AgentTurn> TURN_MAPPER = (rs, rowNum) -> new AgentTurn(
            uuid(rs, "id"),
            uuid(rs, "thread_id"),
            rs.getLong("sequence_no"),
            TurnStatus.valueOf(rs.getString("status")),
            rs.getString("user_input"),
            instant(rs, "created_at"),
            instant(rs, "updated_at")
    );
    private static final RowMapper<AgentTask> TASK_MAPPER = (rs, rowNum) -> new AgentTask(
            uuid(rs, "id"),
            uuid(rs, "thread_id"),
            uuid(rs, "turn_id"),
            TaskKind.valueOf(rs.getString("task_kind")),
            TaskStatus.valueOf(rs.getString("status")),
            new ModelRef(rs.getString("provider_id"), rs.getString("model_id")),
            rs.getInt("max_steps"),
            rs.getInt("max_output_tokens"),
            rs.getBoolean("parallel_tool_calls"),
            rs.getString("configuration_fingerprint"),
            rs.getString("initial_workspace_revision"),
            rs.getInt("attempt"),
            rs.getInt("last_completed_step"),
            rs.getString("lease_owner"),
            nullableInstant(rs, "lease_expires_at"),
            instant(rs, "created_at"),
            instant(rs, "updated_at")
    );
    private static final RowMapper<AgentStep> STEP_MAPPER = (rs, rowNum) -> new AgentStep(
            uuid(rs, "id"),
            uuid(rs, "task_id"),
            rs.getInt("sequence_no"),
            rs.getInt("task_attempt"),
            StepStatus.valueOf(rs.getString("status")),
            rs.getString("snapshot_fingerprint"),
            rs.getString("tool_catalog_hash"),
            rs.getString("world_state_hash"),
            rs.getString("workspace_revision"),
            instant(rs, "created_at"),
            instant(rs, "updated_at")
    );
    private static final RowMapper<TranscriptEntry> TRANSCRIPT_MAPPER = (rs, rowNum) ->
            new TranscriptEntry(
                    rs.getLong("sequence_no"),
                    uuid(rs, "public_id"),
                    uuid(rs, "thread_id"),
                    uuid(rs, "turn_id"),
                    uuid(rs, "task_id"),
                    nullableUuid(rs, "step_id"),
                    TranscriptEntryType.valueOf(rs.getString("entry_type")),
                    rs.getString("call_id"),
                    rs.getString("tool_name"),
                    nullableBoolean(rs, "success"),
                    rs.getString("content"),
                    instant(rs, "created_at")
            );
    private static final RowMapper<ToolExecutionRecord> TOOL_EXECUTION_MAPPER = (rs, rowNum) ->
            new ToolExecutionRecord(
                    uuid(rs, "id"),
                    uuid(rs, "thread_id"),
                    uuid(rs, "turn_id"),
                    uuid(rs, "task_id"),
                    uuid(rs, "step_id"),
                    rs.getInt("call_index"),
                    rs.getString("call_id"),
                    rs.getString("tool_name"),
                    rs.getString("arguments_json"),
                    rs.getString("arguments_hash"),
                    rs.getString("snapshot_fingerprint"),
                    rs.getString("workspace_revision"),
                    rs.getString("retry_mode"),
                    ToolExecutionStatus.valueOf(rs.getString("status")),
                    rs.getInt("attempt"),
                    nullableBoolean(rs, "success"),
                    rs.getString("output"),
                    rs.getString("error_code"),
                    rs.getString("error_message"),
                    rs.getString("failure_kind"),
                    instant(rs, "created_at"),
                    instant(rs, "updated_at")
            );
    private static final RowMapper<QueuedInput> INPUT_MAPPER = (rs, rowNum) -> new QueuedInput(
            rs.getLong("sequence_no"),
            uuid(rs, "public_id"),
            uuid(rs, "thread_id"),
            nullableUuid(rs, "target_turn_id"),
            rs.getString("content"),
            rs.getBoolean("trigger_turn"),
            instant(rs, "created_at")
    );
    private static final RowMapper<AgentItem> ITEM_MAPPER = (rs, rowNum) -> new AgentItem(
            rs.getLong("sequence_no"),
            uuid(rs, "public_id"),
            uuid(rs, "thread_id"),
            uuid(rs, "turn_id"),
            nullableUuid(rs, "task_id"),
            nullableUuid(rs, "step_id"),
            AgentItemType.valueOf(rs.getString("item_type")),
            rs.getString("payload"),
            instant(rs, "created_at")
    );

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    /**
     * 创建 MySQL 状态存储，并校验 JDBC 与事务模板依赖。
     */
    public MySqlAgentStateStore(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.transactionTemplate = Objects.requireNonNull(
                transactionTemplate,
                "transactionTemplate must not be null"
        );
    }
    /**
     * 创建新的持久化 Agent Thread。
     */
    @Override
    public AgentThread createThread(
            UUID threadId,
            ModelRef modelRef,
            WorkspaceRef workspaceRef,
            Instant now
    ) {
        jdbcTemplate.update(
                """
                INSERT INTO agent_thread(
                    id, provider_id, model_id, workspace_id, working_directory,
                    status, version, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, 0, ?, ?)
                """,
                threadId.toString(),
                modelRef.providerId(),
                modelRef.modelId(),
                workspaceRef.workspaceId(),
                workspaceRef.workingDirectory(),
                ThreadStatus.CREATED.name(),
                timestamp(now),
                timestamp(now)
        );
        return AgentThread.create(threadId, modelRef, workspaceRef, now);
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public Optional<AgentThread> findThread(UUID threadId) {
        return first(jdbcTemplate.query(
                """
                SELECT id, provider_id, model_id, workspace_id, working_directory,
                       status, version, created_at, updated_at
                FROM agent_thread
                WHERE id = ?
                """,
                THREAD_MAPPER,
                threadId.toString()
        ));
    }
    /**
     * 更新指定对象的持久化状态。
     */
    @Override
    public void updateThreadStatus(UUID threadId, ThreadStatus status, Instant now) {
        requireSingleRow(jdbcTemplate.update(
                """
                UPDATE agent_thread
                SET status = ?, version = version + 1, updated_at = ?
                WHERE id = ?
                """,
                status.name(),
                timestamp(now),
                threadId.toString()
        ), "thread", threadId);
    }
    /**
     * 创建新的领域对象并持久化其初始状态。
     */
    @Override
    public AgentTurn createTurn(UUID turnId, UUID threadId, String userInput, Instant now) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            lockThread(threadId);
            Long current = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(MAX(sequence_no), 0) FROM agent_turn WHERE thread_id = ?",
                    Long.class,
                    threadId.toString()
            );
            long sequence = (current == null ? 0L : current) + 1L;
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_turn(
                        id, thread_id, sequence_no, status, user_input, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    turnId.toString(),
                    threadId.toString(),
                    sequence,
                    TurnStatus.CREATED.name(),
                    userInput,
                    timestamp(now),
                    timestamp(now)
            );
            return new AgentTurn(
                    turnId, threadId, sequence, TurnStatus.CREATED, userInput, now, now
            );
        }), "create turn");
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public Optional<AgentTurn> findTurn(UUID turnId) {
        return first(jdbcTemplate.query(
                """
                SELECT id, thread_id, sequence_no, status, user_input, created_at, updated_at
                FROM agent_turn
                WHERE id = ?
                """,
                TURN_MAPPER,
                turnId.toString()
        ));
    }
    /**
     * 更新指定对象的持久化状态。
     */
    @Override
    public void updateTurnStatus(UUID turnId, TurnStatus status, Instant now) {
        requireSingleRow(jdbcTemplate.update(
                "UPDATE agent_turn SET status = ?, updated_at = ? WHERE id = ?",
                status.name(),
                timestamp(now),
                turnId.toString()
        ), "turn", turnId);
    }
    /**
     * 插入新的持久化记录，并返回数据库中的稳定表示。
     */
    @Override
    public AgentTask insertTask(AgentTask task) {
        jdbcTemplate.update(
                """
                INSERT INTO agent_task(
                    id, thread_id, turn_id, task_kind, status, provider_id, model_id,
                    max_steps, max_output_tokens, parallel_tool_calls,
                    configuration_fingerprint, initial_workspace_revision,
                    attempt, last_completed_step, lease_owner, lease_expires_at,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                task.id().toString(),
                task.threadId().toString(),
                task.turnId().toString(),
                task.kind().name(),
                task.status().name(),
                task.modelRef().providerId(),
                task.modelRef().modelId(),
                task.maxSteps(),
                task.maxOutputTokens(),
                task.parallelToolCalls(),
                task.configurationFingerprint(),
                task.initialWorkspaceRevision(),
                task.attempt(),
                task.lastCompletedStep(),
                task.leaseOwner(),
                nullableTimestamp(task.leaseExpiresAt()),
                timestamp(task.createdAt()),
                timestamp(task.updatedAt())
        );
        return task;
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public Optional<AgentTask> findTask(UUID taskId) {
        return first(jdbcTemplate.query(taskSelect() + " WHERE id = ?", TASK_MAPPER, taskId.toString()));
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public Optional<AgentTask> findActiveTaskForThread(UUID threadId) {
        List<AgentTask> active = jdbcTemplate.query(
                taskSelect() + """
                 WHERE thread_id = ?
                   AND status NOT IN ('COMPLETED', 'ABORTED', 'RECONCILIATION_REQUIRED',
                                      'FAILED', 'CANCELLED')
                 ORDER BY created_at DESC, id DESC
                 LIMIT 2
                """,
                TASK_MAPPER,
                threadId.toString()
        );
        if (active.size() > 1) {
            throw new IllegalStateException(
                    "Thread has multiple non-terminal tasks: " + threadId
            );
        }
        return active.stream().findFirst();
    }
    /**
     * 保存对象当前状态，并保留调用方提供的并发约束。
     */
    @Override
    public void saveTask(AgentTask task) {
        requireSingleRow(jdbcTemplate.update(
                """
                UPDATE agent_task
                SET task_kind = ?, status = ?, provider_id = ?, model_id = ?,
                    max_steps = ?, max_output_tokens = ?, parallel_tool_calls = ?,
                    configuration_fingerprint = ?, initial_workspace_revision = ?,
                    attempt = ?, last_completed_step = ?, lease_owner = ?, lease_expires_at = ?,
                    updated_at = ?
                WHERE id = ?
                """,
                task.kind().name(),
                task.status().name(),
                task.modelRef().providerId(),
                task.modelRef().modelId(),
                task.maxSteps(),
                task.maxOutputTokens(),
                task.parallelToolCalls(),
                task.configurationFingerprint(),
                task.initialWorkspaceRevision(),
                task.attempt(),
                task.lastCompletedStep(),
                task.leaseOwner(),
                nullableTimestamp(task.leaseExpiresAt()),
                timestamp(task.updatedAt()),
                task.id().toString()
        ), "task", task.id());
    }
    /**
     * 使用比较并交换语义执行原子状态迁移，防止并发终态覆盖。
     */
    @Override
    public boolean compareAndSetTaskStatus(
            UUID taskId,
            Set<TaskStatus> expected,
            TaskStatus status,
            Instant now
    ) {
        if (expected.isEmpty()) {
            return false;
        }
        List<Object> arguments = new ArrayList<>();
        arguments.add(status.name());
        arguments.add(timestamp(now));
        arguments.add(taskId.toString());
        expected.stream().sorted(Comparator.comparing(Enum::name))
                .map(Enum::name)
                .forEach(arguments::add);
        String placeholders = placeholders(expected.size());
        return jdbcTemplate.update(
                "UPDATE agent_task SET status = ?, updated_at = ? WHERE id = ? AND status IN ("
                        + placeholders + ")",
                arguments.toArray()
        ) == 1;
    }
    /**
     * 更新指定对象的持久化状态。
     */
    @Override
    public void updateTaskProgress(UUID taskId, int lastCompletedStep, Instant now) {
        int updated = jdbcTemplate.update(
                """
                UPDATE agent_task
                SET last_completed_step = GREATEST(last_completed_step, ?), updated_at = ?
                WHERE id = ?
                  AND status NOT IN ('COMPLETED', 'ABORTED', 'RECONCILIATION_REQUIRED',
                                     'FAILED', 'CANCELLED')
                """,
                lastCompletedStep,
                timestamp(now),
                taskId.toString()
        );
        if (updated == 0 && findTask(taskId).isEmpty()) {
            throw new IllegalArgumentException("Unknown task: " + taskId);
        }
    }
    /**
     * 尝试获得任务的独占执行租约；冲突时不阻塞并返回失败。
     */
    @Override
    public boolean tryAcquireTaskLease(
            UUID taskId,
            String owner,
            Instant now,
            Instant expiresAt
    ) {
        Boolean acquired = transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(taskId).orElse(null);
            if (task == null || task.status().isTerminal()) {
                return false;
            }
            lockThread(task.threadId());
            boolean leaseAvailable = task.leaseOwner() == null
                    || task.leaseExpiresAt() == null
                    || !task.leaseExpiresAt().isAfter(now)
                    || owner.equals(task.leaseOwner());
            if (!leaseAvailable) {
                return false;
            }
            List<String> conflicting = jdbcTemplate.query(
                    """
                    SELECT id
                    FROM agent_task
                    WHERE thread_id = ?
                      AND id <> ?
                      AND status NOT IN ('COMPLETED', 'ABORTED', 'RECONCILIATION_REQUIRED',
                                         'FAILED', 'CANCELLED')
                      AND lease_owner IS NOT NULL
                      AND lease_expires_at > ?
                    FOR UPDATE
                    """,
                    (rs, rowNum) -> rs.getString("id"),
                    task.threadId().toString(),
                    taskId.toString(),
                    timestamp(now)
            );
            if (!conflicting.isEmpty()) {
                return false;
            }
            return jdbcTemplate.update(
                    """
                    UPDATE agent_task
                    SET lease_owner = ?, lease_expires_at = ?, updated_at = ?
                    WHERE id = ?
                    """,
                    owner,
                    timestamp(expiresAt),
                    timestamp(now),
                    taskId.toString()
            ) == 1;
        });
        boolean result = Boolean.TRUE.equals(acquired);
        if (result && LOGGER.isDebugEnabled()) {
            // 租约拥有者属于调度元数据，可以安全记录；这里不输出任务输入或模型上下文。
            LOGGER.debug(
                    "infinity.agent.store.lease_acquired",
                    AgentLogContext.taskOnly(taskId),
                    "owner=" + owner
            );
        }
        return result;
    }
    /**
     * 续期当前 Runtime 持有的任务租约。
     */
    @Override
    public boolean renewTaskLease(UUID taskId, String owner, Instant now, Instant expiresAt) {
        return jdbcTemplate.update(
                """
                UPDATE agent_task
                SET lease_expires_at = ?, updated_at = ?
                WHERE id = ? AND lease_owner = ?
                  AND status NOT IN ('COMPLETED', 'ABORTED', 'RECONCILIATION_REQUIRED',
                                     'FAILED', 'CANCELLED')
                """,
                timestamp(expiresAt),
                timestamp(now),
                taskId.toString(),
                owner
        ) == 1;
    }
    /**
     * 释放当前 Runtime 持有的任务租约或资源。
     */
    @Override
    public void releaseTaskLease(UUID taskId, String owner, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE agent_task
                SET lease_owner = NULL, lease_expires_at = NULL, updated_at = ?
                WHERE id = ? AND lease_owner = ?
                """,
                timestamp(now),
                taskId.toString(),
                owner
        );
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public List<AgentTask> findRecoverableTasks(Instant now) {
        return jdbcTemplate.query(
                taskSelect() + """
                 WHERE status IN ('QUEUED', 'RUNNING', 'RECOVERING', 'INTERRUPTING')
                   AND (lease_expires_at IS NULL OR lease_expires_at <= ?)
                 ORDER BY created_at, id
                """,
                TASK_MAPPER,
                timestamp(now)
        );
    }
    /**
     * 在事务内锁定任务，核对尝试次数和失效租约，并原子抢占恢复执行权。
     */
    @Override
    public Optional<AgentTask> beginTaskRecovery(
            UUID taskId,
            int expectedAttempt,
            String leaseOwner,
            Instant now,
            Instant leaseExpiresAt
    ) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(taskId).orElse(null);
            if (task == null
                    || task.attempt() != expectedAttempt
                    || !task.status().mayNeedRestartRecovery()
                    || task.status() == TaskStatus.INTERRUPTING
                    || task.hasLiveLease(now)) {
                return Optional.<AgentTask>empty();
            }
            lockThread(task.threadId());
            List<String> conflicting = jdbcTemplate.query(
                    """
                    SELECT id
                    FROM agent_task
                    WHERE thread_id = ?
                      AND id <> ?
                      AND status NOT IN ('COMPLETED', 'ABORTED', 'RECONCILIATION_REQUIRED',
                                         'FAILED', 'CANCELLED')
                      AND lease_owner IS NOT NULL
                      AND lease_expires_at > ?
                    FOR UPDATE
                    """,
                    (rs, rowNum) -> rs.getString("id"),
                    task.threadId().toString(),
                    taskId.toString(),
                    timestamp(now)
            );
            if (!conflicting.isEmpty()) {
                return Optional.<AgentTask>empty();
            }

            AgentTask recovering = task.startRecovery(now)
                    .withLease(leaseOwner, leaseExpiresAt, now);
            int updated = jdbcTemplate.update(
                    """
                    UPDATE agent_task
                    SET status = ?, attempt = ?, lease_owner = ?, lease_expires_at = ?, updated_at = ?
                    WHERE id = ? AND attempt = ?
                    """,
                    recovering.status().name(),
                    recovering.attempt(),
                    recovering.leaseOwner(),
                    timestamp(recovering.leaseExpiresAt()),
                    timestamp(now),
                    taskId.toString(),
                    expectedAttempt
            );
            return updated == 1 ? Optional.of(recovering) : Optional.empty();
        }), "begin task recovery");
    }
    /**
     * 插入新的持久化记录，并返回数据库中的稳定表示。
     */
    @Override
    public AgentStep insertStep(AgentStep step) {
        jdbcTemplate.update(
                """
                INSERT INTO agent_step(
                    id, task_id, sequence_no, task_attempt, status,
                    snapshot_fingerprint, tool_catalog_hash, world_state_hash,
                    workspace_revision, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                step.id().toString(),
                step.taskId().toString(),
                step.sequence(),
                step.taskAttempt(),
                step.status().name(),
                step.snapshotFingerprint(),
                step.toolCatalogHash(),
                step.worldStateHash(),
                step.workspaceRevision(),
                timestamp(step.createdAt()),
                timestamp(step.updatedAt())
        );
        return step;
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public Optional<AgentStep> findStep(UUID stepId) {
        return first(jdbcTemplate.query(stepSelect() + " WHERE id = ?", STEP_MAPPER, stepId.toString()));
    }
    /**
     * 按照稳定顺序返回符合条件的持久化对象列表。
     */
    @Override
    public List<AgentStep> listSteps(UUID taskId) {
        return jdbcTemplate.query(
                stepSelect() + " WHERE task_id = ? ORDER BY sequence_no, task_attempt, created_at",
                STEP_MAPPER,
                taskId.toString()
        );
    }
    /**
     * 保存对象当前状态，并保留调用方提供的并发约束。
     */
    @Override
    public void saveStep(AgentStep step) {
        requireSingleRow(jdbcTemplate.update(
                """
                UPDATE agent_step
                SET status = ?, snapshot_fingerprint = ?, tool_catalog_hash = ?,
                    world_state_hash = ?, workspace_revision = ?, updated_at = ?
                WHERE id = ?
                """,
                step.status().name(),
                step.snapshotFingerprint(),
                step.toolCatalogHash(),
                step.worldStateHash(),
                step.workspaceRevision(),
                timestamp(step.updatedAt()),
                step.id().toString()
        ), "step", step.id());
    }
    /**
     * 批量标记符合条件的未完成记录，并返回受影响结果。
     */
    @Override
    public void markIncompleteStepsAborted(UUID taskId, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE agent_step
                SET status = 'ABORTED', updated_at = ?
                WHERE task_id = ? AND status NOT IN ('COMPLETED', 'FAILED', 'ABORTED')
                """,
                timestamp(now),
                taskId.toString()
        );
    }
    /**
     * 将步骤实际使用的分区化世界状态快照写入独立上下文表。
     *
     * <p>快照头与全部分区在同一个事务中替换，避免恢复器观察到只有部分分区的中间状态。</p>
     *
     * @param threadId 会话标识
     * @param turnId 轮次标识
     * @param taskId 任务标识
     * @param stepId 步骤标识
     * @param snapshot 世界状态快照
     * @param now 持久化时间
     */
    @Override
    public void saveWorldStateSnapshot(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            WorldStateSnapshot snapshot,
            Instant now
    ) {
        Objects.requireNonNull(snapshot, "snapshot 不能为空");
        requiredTransactionResult(transactionTemplate.execute(status -> {
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_context_snapshot(
                        step_id, thread_id, turn_id, task_id, workspace_revision,
                        snapshot_hash, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE
                        workspace_revision = VALUES(workspace_revision),
                        snapshot_hash = VALUES(snapshot_hash),
                        created_at = VALUES(created_at)
                    """,
                    stepId.toString(),
                    threadId.toString(),
                    turnId.toString(),
                    taskId.toString(),
                    snapshot.workspaceRevision(),
                    snapshot.hash(),
                    timestamp(now)
            );
            jdbcTemplate.update(
                    "DELETE FROM agent_context_section WHERE step_id = ?",
                    stepId.toString()
            );
            for (int index = 0; index < snapshot.sections().size(); index++) {
                WorldStateSectionSnapshot section = snapshot.sections().get(index);
                jdbcTemplate.update(
                        """
                        INSERT INTO agent_context_section(
                            step_id, section_order, section_id, comparison_state,
                            model_context, section_hash
                        ) VALUES (?, ?, ?, ?, ?, ?)
                        """,
                        stepId.toString(),
                        index,
                        section.sectionId(),
                        section.comparisonState(),
                        section.modelContext(),
                        section.hash()
                );
            }
            return Boolean.TRUE;
        }), "保存世界状态快照");
    }

    /**
     * 查询指定步骤实际使用的世界状态快照。
     *
     * @param stepId 步骤标识
     * @return 完整分区化快照
     */
    @Override
    public Optional<WorldStateSnapshot> findWorldStateSnapshot(UUID stepId) {
        List<WorldStateSnapshotHeader> headers = jdbcTemplate.query(
                """
                SELECT workspace_revision, snapshot_hash
                FROM agent_context_snapshot
                WHERE step_id = ?
                """,
                (resultSet, rowNumber) -> new WorldStateSnapshotHeader(
                        resultSet.getString("workspace_revision"),
                        resultSet.getString("snapshot_hash")
                ),
                stepId.toString()
        );
        if (headers.isEmpty()) {
            return Optional.empty();
        }
        WorldStateSnapshotHeader header = headers.getFirst();
        List<WorldStateSectionSnapshot> sections = jdbcTemplate.query(
                """
                SELECT section_id, comparison_state, model_context, section_hash
                FROM agent_context_section
                WHERE step_id = ?
                ORDER BY section_order
                """,
                (resultSet, rowNumber) -> new WorldStateSectionSnapshot(
                        resultSet.getString("section_id"),
                        resultSet.getString("comparison_state"),
                        resultSet.getString("model_context"),
                        resultSet.getString("section_hash")
                ),
                stepId.toString()
        );
        return Optional.of(new WorldStateSnapshot(
                header.workspaceRevision(),
                sections,
                header.snapshotHash()
        ));
    }

    /**
     * 查询任务最近一个已完成步骤的世界状态快照。
     *
     * @param taskId 任务标识
     * @return 最近完成快照
     */
    @Override
    public Optional<WorldStateSnapshot> findLatestCompletedWorldStateSnapshot(UUID taskId) {
        List<String> stepIds = jdbcTemplate.query(
                """
                SELECT context_snapshot.step_id
                FROM agent_context_snapshot context_snapshot
                JOIN agent_step step_record ON step_record.id = context_snapshot.step_id
                WHERE context_snapshot.task_id = ? AND step_record.status = 'COMPLETED'
                ORDER BY step_record.sequence_no DESC, step_record.task_attempt DESC
                LIMIT 1
                """,
                (resultSet, rowNumber) -> resultSet.getString("step_id"),
                taskId.toString()
        );
        if (stepIds.isEmpty()) {
            return Optional.empty();
        }
        return findWorldStateSnapshot(UUID.fromString(stepIds.getFirst()));
    }

    /**
     * 保存上下文快照头部的工作区版本和整体指纹。
     *
     * @param workspaceRevision 工作区版本
     * @param snapshotHash 快照指纹
     */
    private record WorldStateSnapshotHeader(
            String workspaceRevision,
            String snapshotHash
    ) {
    }

    /**
     * 以追加方式写入不可变事件或会话记录。
     */
    @Override
    public TranscriptEntry appendTranscript(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            TranscriptEntryType type,
            String callId,
            String toolName,
            Boolean success,
            String content,
            Instant now
    ) {
        long sequence = insertWithGeneratedKey(
                """
                INSERT INTO agent_transcript(
                    public_id, thread_id, turn_id, task_id, step_id, entry_type,
                    call_id, tool_name, success, content, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                statement -> {
                    statement.setString(1, publicId.toString());
                    statement.setString(2, threadId.toString());
                    statement.setString(3, turnId.toString());
                    statement.setString(4, taskId.toString());
                    setNullableUuid(statement, 5, stepId);
                    statement.setString(6, type.name());
                    setNullableString(statement, 7, callId);
                    setNullableString(statement, 8, toolName);
                    setNullableBoolean(statement, 9, success);
                    statement.setString(10, content);
                    statement.setTimestamp(11, timestamp(now));
                }
        );
        return new TranscriptEntry(
                sequence, publicId, threadId, turnId, taskId, stepId, type, callId, toolName,
                success, content, now
        );
    }
    /**
     * 按照稳定顺序返回符合条件的持久化对象列表。
     */
    @Override
    public List<TranscriptEntry> listThreadTranscript(UUID threadId) {
        return jdbcTemplate.query(
                transcriptSelect() + " WHERE thread_id = ? ORDER BY sequence_no",
                TRANSCRIPT_MAPPER,
                threadId.toString()
        );
    }
    /**
     * 按照稳定顺序返回符合条件的持久化对象列表。
     */
    @Override
    public List<TranscriptEntry> listTaskTranscript(UUID taskId) {
        return jdbcTemplate.query(
                transcriptSelect() + " WHERE task_id = ? ORDER BY sequence_no",
                TRANSCRIPT_MAPPER,
                taskId.toString()
        );
    }
    /**
     * 插入新的持久化记录，并返回数据库中的稳定表示。
     */
    @Override
    public ToolExecutionRecord insertToolExecution(ToolExecutionRecord execution) {
        jdbcTemplate.update(
                """
                INSERT INTO agent_tool_execution(
                    id, thread_id, turn_id, task_id, step_id, call_index,
                    call_id, tool_name, arguments_json, arguments_hash,
                    snapshot_fingerprint, workspace_revision, retry_mode, status,
                    attempt, success, output, error_code, error_message, failure_kind,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                toolExecutionArguments(execution)
        );
        return execution;
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public Optional<ToolExecutionRecord> findToolExecution(UUID taskId, String callId) {
        return first(jdbcTemplate.query(
                toolExecutionSelect() + " WHERE task_id = ? AND call_id = ?",
                TOOL_EXECUTION_MAPPER,
                taskId.toString(),
                callId
        ));
    }
    /**
     * 按照稳定顺序返回符合条件的持久化对象列表。
     */
    @Override
    public List<ToolExecutionRecord> listToolExecutions(UUID taskId) {
        return jdbcTemplate.query(
                toolExecutionSelect() + " WHERE task_id = ? ORDER BY call_index, created_at",
                TOOL_EXECUTION_MAPPER,
                taskId.toString()
        );
    }
    /**
     * 保存对象当前状态，并保留调用方提供的并发约束。
     */
    @Override
    public void saveToolExecution(ToolExecutionRecord execution) {
        requireSingleRow(jdbcTemplate.update(
                """
                UPDATE agent_tool_execution
                SET step_id = ?, call_index = ?, tool_name = ?, arguments_json = ?,
                    arguments_hash = ?, snapshot_fingerprint = ?, workspace_revision = ?,
                    retry_mode = ?, status = ?, attempt = ?, success = ?, output = ?,
                    error_code = ?, error_message = ?, failure_kind = ?, updated_at = ?
                WHERE id = ?
                """,
                execution.stepId().toString(),
                execution.callIndex(),
                execution.toolName(),
                execution.argumentsJson(),
                execution.argumentsHash(),
                execution.snapshotFingerprint(),
                execution.workspaceRevision(),
                execution.retryMode(),
                execution.status().name(),
                execution.attempt(),
                execution.success(),
                execution.output(),
                execution.errorCode(),
                execution.errorMessage(),
                execution.failureKind(),
                timestamp(execution.updatedAt()),
                execution.id().toString()
        ), "tool execution", execution.id());
    }
    /**
     * 使用比较并交换语义执行原子状态迁移，防止并发终态覆盖。
     */
    @Override
    public boolean compareAndSetToolExecution(
            UUID taskId,
            String callId,
            Set<ToolExecutionStatus> expected,
            ToolExecutionRecord replacement
    ) {
        Objects.requireNonNull(replacement, "replacement must not be null");
        if (expected.isEmpty()) {
            return false;
        }
        if (!replacement.taskId().equals(taskId) || !replacement.callId().equals(callId)) {
            throw new IllegalArgumentException("Replacement identity does not match task/call key");
        }

        List<Object> arguments = new ArrayList<>();
        arguments.add(replacement.stepId().toString());
        arguments.add(replacement.callIndex());
        arguments.add(replacement.toolName());
        arguments.add(replacement.argumentsJson());
        arguments.add(replacement.argumentsHash());
        arguments.add(replacement.snapshotFingerprint());
        arguments.add(replacement.workspaceRevision());
        arguments.add(replacement.retryMode());
        arguments.add(replacement.status().name());
        arguments.add(replacement.attempt());
        arguments.add(replacement.success());
        arguments.add(replacement.output());
        arguments.add(replacement.errorCode());
        arguments.add(replacement.errorMessage());
        arguments.add(replacement.failureKind());
        arguments.add(timestamp(replacement.updatedAt()));
        arguments.add(replacement.id().toString());
        arguments.add(taskId.toString());
        arguments.add(callId);
        expected.stream().sorted(Comparator.comparing(Enum::name))
                .map(Enum::name)
                .forEach(arguments::add);

        return jdbcTemplate.update(
                """
                UPDATE agent_tool_execution
                SET step_id = ?, call_index = ?, tool_name = ?, arguments_json = ?,
                    arguments_hash = ?, snapshot_fingerprint = ?, workspace_revision = ?,
                    retry_mode = ?, status = ?, attempt = ?, success = ?, output = ?,
                    error_code = ?, error_message = ?, failure_kind = ?, updated_at = ?
                WHERE id = ? AND task_id = ? AND call_id = ? AND status IN (
                """ + placeholders(expected.size()) + ")",
                arguments.toArray()
        ) == 1;
    }
    /**
     * 批量标记符合条件的未完成记录，并返回受影响结果。
     */
    @Override
    public List<ToolExecutionRecord> markRunningToolExecutionsUnknown(UUID taskId, Instant now) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            List<ToolExecutionRecord> running = jdbcTemplate.query(
                    toolExecutionSelect()
                            + " WHERE task_id = ? AND status = 'RUNNING' ORDER BY call_index FOR UPDATE",
                    TOOL_EXECUTION_MAPPER,
                    taskId.toString()
            );
            List<ToolExecutionRecord> unknown = new ArrayList<>(running.size());
            for (ToolExecutionRecord execution : running) {
                ToolExecutionRecord changed = copyUnknown(execution, now);
                saveToolExecution(changed);
                unknown.add(changed);
            }
            return List.copyOf(unknown);
        }), "mark running tool executions unknown");
    }
    /**
     * 根据工具是否跨过派发边界关闭未完成工具账本。
     */
    @Override
    public ToolAbortSummary closeOpenToolExecutionsForAbort(UUID taskId, Instant now) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            List<ToolExecutionRecord> open = jdbcTemplate.query(
                    toolExecutionSelect()
                            + " WHERE task_id = ? AND status IN ('PLANNED', 'RUNNING') "
                            + "ORDER BY call_index FOR UPDATE",
                    TOOL_EXECUTION_MAPPER,
                    taskId.toString()
            );
            int abortedBeforeDispatch = 0;
            int unknownAfterDispatch = 0;
            for (ToolExecutionRecord execution : open) {
                ToolExecutionRecord changed;
                if (execution.status() == ToolExecutionStatus.PLANNED) {
                    changed = copyToolExecution(
                            execution,
                            ToolExecutionStatus.ABORTED,
                            false,
                            null,
                            "TASK_ABORTED_BEFORE_DISPATCH",
                            "Task was aborted before tool dispatch",
                            "CANCELLED",
                            now
                    );
                    abortedBeforeDispatch++;
                } else {
                    changed = copyToolExecution(
                            execution,
                            ToolExecutionStatus.UNKNOWN,
                            null,
                            null,
                            "TASK_ABORTED_DURING_EXECUTION",
                            "Task was aborted after tool dispatch; side effect is unknown",
                            "FATAL",
                            now
                    );
                    unknownAfterDispatch++;
                }
                saveToolExecution(changed);
            }
            return new ToolAbortSummary(abortedBeforeDispatch, unknownAfterDispatch);
        }), "close open tool executions for abort");
    }
    /**
     * 把输入或动作追加到有界队列，供后续安全边界消费。
     */
    @Override
    public QueuedInput enqueueInput(
            UUID publicId,
            UUID threadId,
            UUID targetTurnId,
            String content,
            boolean triggerTurn,
            Instant now
    ) {
        long sequence = insertInput(publicId, threadId, targetTurnId, content, triggerTurn, now);
        return new QueuedInput(
                sequence, publicId, threadId, targetTurnId, content, triggerTurn, now
        );
    }
    /**
     * 在会话行锁保护下确认目标任务仍然活动，并原子写入 Steer 输入。
     */
    @Override
    public Optional<QueuedInput> tryEnqueueInputForActiveTask(
            UUID publicId,
            UUID threadId,
            UUID targetTurnId,
            UUID targetTaskId,
            String content,
            boolean triggerTurn,
            Instant now
    ) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(targetTaskId).orElse(null);
            if (task == null
                    || !task.threadId().equals(threadId)
                    || !task.turnId().equals(targetTurnId)
                    || task.status().isTerminal()
                    || task.status() == TaskStatus.INTERRUPTING) {
                return Optional.<QueuedInput>empty();
            }
            long sequence = insertInput(
                    publicId, threadId, targetTurnId, content, triggerTurn, now
            );
            return Optional.of(new QueuedInput(
                    sequence, publicId, threadId, targetTurnId, content, triggerTurn, now
            ));
        }), "enqueue active task input");
    }
    /**
     * 按入队顺序提取并标记已经消费的待处理输入。
     */
    @Override
    public List<QueuedInput> drainInputs(UUID threadId, UUID turnId) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            List<QueuedInput> inputs = jdbcTemplate.query(
                    """
                    SELECT sequence_no, public_id, thread_id, target_turn_id,
                           content, trigger_turn, created_at
                    FROM agent_input_queue
                    WHERE thread_id = ? AND (target_turn_id IS NULL OR target_turn_id = ?)
                    ORDER BY sequence_no
                    FOR UPDATE
                    """,
                    INPUT_MAPPER,
                    threadId.toString(),
                    turnId.toString()
            );
            if (!inputs.isEmpty()) {
                jdbcTemplate.update(
                        """
                        DELETE FROM agent_input_queue
                        WHERE thread_id = ? AND (target_turn_id IS NULL OR target_turn_id = ?)
                        """,
                        threadId.toString(),
                        turnId.toString()
                );
            }
            return List.copyOf(inputs);
        }), "drain inputs");
    }
    /**
     * 判断当前对象是否满足指定条件。
     */
    @Override
    public boolean hasPendingInput(UUID threadId, UUID turnId) {
        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM agent_input_queue
                WHERE thread_id = ? AND (target_turn_id IS NULL OR target_turn_id = ?)
                """,
                Integer.class,
                threadId.toString(),
                turnId.toString()
        );
        return count != null && count > 0;
    }
    /**
     * 以追加方式写入不可变事件或会话记录。
     */
    @Override
    public AgentItem appendItem(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            AgentItemType type,
            String payload,
            Instant now
    ) {
        long sequence = insertWithGeneratedKey(
                """
                INSERT INTO agent_item(
                    public_id, thread_id, turn_id, task_id, step_id,
                    item_type, payload, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                statement -> {
                    statement.setString(1, publicId.toString());
                    statement.setString(2, threadId.toString());
                    statement.setString(3, turnId.toString());
                    setNullableUuid(statement, 4, taskId);
                    setNullableUuid(statement, 5, stepId);
                    statement.setString(6, type.name());
                    statement.setString(7, payload);
                    statement.setTimestamp(8, timestamp(now));
                }
        );
        return new AgentItem(
                sequence, publicId, threadId, turnId, taskId, stepId, type, payload, now
        );
    }
    /**
     * 查询指定 Thread 的追加式生命周期事件。
     */
    @Override
    public List<AgentItem> listItems(UUID threadId) {
        return jdbcTemplate.query(
                """
                SELECT sequence_no, public_id, thread_id, turn_id, task_id, step_id,
                       item_type, payload, created_at
                FROM agent_item
                WHERE thread_id = ?
                ORDER BY sequence_no
                """,
                ITEM_MAPPER,
                threadId.toString()
        );
    }

    /**
     * 使用行级排他锁读取任务，供同一事务内的租约和状态判断使用。
     */
    private Optional<AgentTask> lockTask(UUID taskId) {
        return first(jdbcTemplate.query(
                taskSelect() + " WHERE id = ? FOR UPDATE",
                TASK_MAPPER,
                taskId.toString()
        ));
    }

    /**
     * 锁定会话行，保证活动任务判断与输入写入在同一事务中串行。
     */
    private void lockThread(UUID threadId) {
        List<String> rows = jdbcTemplate.query(
                "SELECT id FROM agent_thread WHERE id = ? FOR UPDATE",
                (rs, rowNum) -> rs.getString("id"),
                threadId.toString()
        );
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Unknown thread: " + threadId);
        }
    }

    /**
     * 写入一条待处理输入并返回数据库生成的全局顺序号。
     */
    private long insertInput(
            UUID publicId,
            UUID threadId,
            UUID targetTurnId,
            String content,
            boolean triggerTurn,
            Instant now
    ) {
        return insertWithGeneratedKey(
                """
                INSERT INTO agent_input_queue(
                    public_id, thread_id, target_turn_id, content, trigger_turn, created_at
                ) VALUES (?, ?, ?, ?, ?, ?)
                """,
                statement -> {
                    statement.setString(1, publicId.toString());
                    statement.setString(2, threadId.toString());
                    setNullableUuid(statement, 3, targetTurnId);
                    statement.setString(4, content);
                    statement.setBoolean(5, triggerTurn);
                    statement.setTimestamp(6, timestamp(now));
                }
        );
    }

    /**
     * 执行插入语句并返回数据库生成的主键；未返回主键时立即失败。
     */
    private long insertWithGeneratedKey(String sql, StatementBinder binder) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    sql,
                    Statement.RETURN_GENERATED_KEYS
            );
            binder.bind(statement);
            return statement;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("MySQL did not return a generated sequence");
        }
        return key.longValue();
    }

    /**
     * 按照工具账本插入语句的列顺序构造 JDBC 参数数组。
     */
    private static Object[] toolExecutionArguments(ToolExecutionRecord execution) {
        return new Object[]{
                execution.id().toString(),
                execution.threadId().toString(),
                execution.turnId().toString(),
                execution.taskId().toString(),
                execution.stepId().toString(),
                execution.callIndex(),
                execution.callId(),
                execution.toolName(),
                execution.argumentsJson(),
                execution.argumentsHash(),
                execution.snapshotFingerprint(),
                execution.workspaceRevision(),
                execution.retryMode(),
                execution.status().name(),
                execution.attempt(),
                execution.success(),
                execution.output(),
                execution.errorCode(),
                execution.errorMessage(),
                execution.failureKind(),
                timestamp(execution.createdAt()),
                timestamp(execution.updatedAt())
        };
    }

    /**
     * 基于数据库读取的工具账本创建状态、输出和错误字段更新后的不可变副本。
     */
    private static ToolExecutionRecord copyToolExecution(
            ToolExecutionRecord execution,
            ToolExecutionStatus status,
            Boolean success,
            String output,
            String errorCode,
            String errorMessage,
            String failureKind,
            Instant now
    ) {
        return new ToolExecutionRecord(
                execution.id(),
                execution.threadId(),
                execution.turnId(),
                execution.taskId(),
                execution.stepId(),
                execution.callIndex(),
                execution.callId(),
                execution.toolName(),
                execution.argumentsJson(),
                execution.argumentsHash(),
                execution.snapshotFingerprint(),
                execution.workspaceRevision(),
                execution.retryMode(),
                status,
                execution.attempt(),
                success,
                output,
                errorCode,
                errorMessage,
                failureKind,
                execution.createdAt(),
                now
        );
    }

    /**
     * 把租约失效时仍处于运行状态的工具复制为副作用未知账本。
     */
    private static ToolExecutionRecord copyUnknown(ToolExecutionRecord execution, Instant now) {
        return new ToolExecutionRecord(
                execution.id(),
                execution.threadId(),
                execution.turnId(),
                execution.taskId(),
                execution.stepId(),
                execution.callIndex(),
                execution.callId(),
                execution.toolName(),
                execution.argumentsJson(),
                execution.argumentsHash(),
                execution.snapshotFingerprint(),
                execution.workspaceRevision(),
                execution.retryMode(),
                ToolExecutionStatus.UNKNOWN,
                execution.attempt(),
                null,
                null,
                "PROCESS_RESTART",
                "Tool was running when its task lease expired",
                "FATAL",
                execution.createdAt(),
                now
        );
    }

    /**
     * 返回读取任务完整持久化字段的基础查询语句。
     */
    private static String taskSelect() {
        return """
                SELECT id, thread_id, turn_id, task_kind, status, provider_id, model_id,
                       max_steps, max_output_tokens, parallel_tool_calls,
                       configuration_fingerprint, initial_workspace_revision,
                       attempt, last_completed_step, lease_owner, lease_expires_at,
                       created_at, updated_at
                FROM agent_task
                """;
    }

    /**
     * 返回读取步骤完整持久化字段的基础查询语句。
     */
    private static String stepSelect() {
        return """
                SELECT id, task_id, sequence_no, task_attempt, status,
                       snapshot_fingerprint, tool_catalog_hash, world_state_hash,
                       workspace_revision, created_at, updated_at
                FROM agent_step
                """;
    }

    /**
     * 返回读取会话记录完整持久化字段的基础查询语句。
     */
    private static String transcriptSelect() {
        return """
                SELECT sequence_no, public_id, thread_id, turn_id, task_id, step_id,
                       entry_type, call_id, tool_name, success, content, created_at
                FROM agent_transcript
                """;
    }

    /**
     * 返回读取工具执行账本完整持久化字段的基础查询语句。
     */
    private static String toolExecutionSelect() {
        return """
                SELECT id, thread_id, turn_id, task_id, step_id, call_index,
                       call_id, tool_name, arguments_json,
                       arguments_hash, snapshot_fingerprint, workspace_revision,
                       retry_mode, status, attempt, success, output, error_code,
                       error_message, failure_kind, created_at, updated_at
                FROM agent_tool_execution
                """;
    }

    /**
     * 生成指定数量的 JDBC 参数占位符，并使用逗号连接。
     */
    private static String placeholders(int count) {
        return String.join(", ", java.util.Collections.nCopies(count, "?"));
    }

    /**
     * 返回列表中的第一个元素；列表为空时返回空结果。
     */
    private static <T> Optional<T> first(List<T> values) {
        return values.stream().findFirst();
    }

    /**
     * 校验事务回调必须返回结果，避免把空值误判为事务成功。
     */
    private static <T> T requiredTransactionResult(T result, String operation) {
        if (result == null) {
            throw new IllegalStateException("Transaction returned no result for " + operation);
        }
        return result;
    }

    /**
     * 把必填时间转换为 JDBC 时间戳。
     */
    private static Timestamp timestamp(Instant instant) {
        return Timestamp.from(Objects.requireNonNull(instant, "instant must not be null"));
    }

    /**
     * 把可空时间转换为 JDBC 时间戳。
     */
    private static Timestamp nullableTimestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    /**
     * 从结果集必填字符列读取 UUID。
     */
    private static UUID uuid(ResultSet resultSet, String column) throws SQLException {
        return UUID.fromString(resultSet.getString(column));
    }

    /**
     * 从结果集可空字符列读取 UUID。
     */
    private static UUID nullableUuid(ResultSet resultSet, String column) throws SQLException {
        String value = resultSet.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    /**
     * 从结果集必填时间戳列读取时间。
     */
    private static Instant instant(ResultSet resultSet, String column) throws SQLException {
        return resultSet.getTimestamp(column).toInstant();
    }

    /**
     * 从结果集可空时间戳列读取时间。
     */
    private static Instant nullableInstant(ResultSet resultSet, String column) throws SQLException {
        Timestamp value = resultSet.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    /**
     * 从结果集读取可空布尔值，并通过 wasNull 区分 false 与空值。
     */
    private static Boolean nullableBoolean(ResultSet resultSet, String column) throws SQLException {
        boolean value = resultSet.getBoolean(column);
        return resultSet.wasNull() ? null : value;
    }

    /**
     * 把可空 UUID 写入预编译语句；空值使用字符列空类型。
     */
    private static void setNullableUuid(
            PreparedStatement statement,
            int index,
            UUID value
    ) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.CHAR);
        } else {
            statement.setString(index, value.toString());
        }
    }

    /**
     * 把可空字符串写入预编译语句。
     */
    private static void setNullableString(
            PreparedStatement statement,
            int index,
            String value
    ) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.VARCHAR);
        } else {
            statement.setString(index, value);
        }
    }

    /**
     * 把可空布尔值写入预编译语句。
     */
    private static void setNullableBoolean(
            PreparedStatement statement,
            int index,
            Boolean value
    ) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.BOOLEAN);
        } else {
            statement.setBoolean(index, value);
        }
    }

    /**
     * 校验更新语句恰好影响一行，否则按对象不存在处理。
     */
    private static void requireSingleRow(int updated, String entity, UUID id) {
        if (updated != 1) {
            throw new IllegalArgumentException("Unknown " + entity + ": " + id);
        }
    }

    /**
     * 封装预编译语句参数绑定逻辑。
     *
     * <p>该接口让通用更新模板只负责事务和受影响行数校验，具体 SQL 参数顺序由调用方提供。</p>
     */
    @FunctionalInterface
    private interface StatementBinder {
        /**
         * 把调用方提供的参数按既定顺序绑定到预编译语句。
         */
        void bind(PreparedStatement statement) throws SQLException;
    }
}
