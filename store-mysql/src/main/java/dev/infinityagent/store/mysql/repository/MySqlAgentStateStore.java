package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.compaction.model.CompactionMode;
import dev.infinityagent.compaction.model.CompactionRecord;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.domain.turn.TurnInputKind;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.model.TaskModelSnapshot;
import dev.infinityagent.domain.task.QueuedInput;
import dev.infinityagent.domain.task.InputStatus;
import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.task.TaskKind;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.tool.ToolExecutionRecord;
import dev.infinityagent.domain.tool.ToolExecutionStatus;
import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.transcript.ProviderStateRef;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.store.ActiveTaskCreation;
import dev.infinityagent.runtime.store.ActiveTaskConflictException;
import dev.infinityagent.runtime.store.FinalResponseFinalization;
import dev.infinityagent.runtime.store.ItemWrite;
import dev.infinityagent.runtime.store.ModelOutputBatch;
import dev.infinityagent.runtime.store.ModelResponseFailureFinalization;
import dev.infinityagent.runtime.store.ModelStepPreparation;
import dev.infinityagent.runtime.store.TaskFinalization;
import dev.infinityagent.runtime.store.TaskFinalizationOutcome;
import dev.infinityagent.runtime.store.TaskInterruptionOutcome;
import dev.infinityagent.runtime.store.TaskInterruptionRequest;
import dev.infinityagent.runtime.store.ToolObservationBatch;
import dev.infinityagent.runtime.store.TranscriptWrite;
import dev.infinityagent.runtime.cancellation.ToolAbortSummary;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.rollout.model.RolloutRecordDraft;
import dev.infinityagent.rollout.model.RolloutRecordType;
import dev.infinityagent.rollout.model.StableRolloutPayload;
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
import java.util.Base64;

/**
 * 使用 MySQL InnoDB 实现 Runtime 状态、租约、工具账本和输入队列。
 */
public final class MySqlAgentStateStore implements AgentStateStore {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(MySqlAgentStateStore.class);
    private static final Set<TaskStatus> INTERRUPTIBLE_TASK_STATUSES = Set.of(
            TaskStatus.CREATED,
            TaskStatus.QUEUED,
            TaskStatus.RUNNING,
            TaskStatus.RECOVERING,
            TaskStatus.WAITING_APPROVAL
    );

    private static final RowMapper<AgentThread> THREAD_MAPPER = (rs, rowNum) -> new AgentThread(
            uuid(rs, "id"),
            new TenantRef(rs.getString("tenant_id")),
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
            TurnInputKind.valueOf(rs.getString("input_kind")),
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
            new TaskModelSnapshot(
                    new ModelRef(rs.getString("provider_id"), rs.getString("model_id")),
                    rs.getString("model_protocol"),
                    rs.getString("model_base_instructions"),
                    rs.getBoolean("model_function_tools"),
                    rs.getBoolean("model_parallel_tool_calls"),
                    rs.getBoolean("model_strict_tool_schema"),
                    rs.getBoolean("model_reasoning_state_replay"),
                    rs.getString("model_protocol_profile_fingerprint"),
                    rs.getString("model_provider_route_fingerprint")
            ),
            rs.getInt("max_steps"),
            rs.getInt("max_output_tokens"),
            rs.getBoolean("parallel_tool_calls"),
            rs.getString("configuration_fingerprint"),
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
                    providerState(rs),
                    rs.getString("content"),
                    instant(rs, "created_at")
            );
    private static final RowMapper<ToolExecutionRecord> TOOL_EXECUTION_MAPPER = (rs, rowNum) ->
            new ToolExecutionRecord(
                    uuid(rs, "id"),
                    uuid(rs, "thread_id"),
                    uuid(rs, "turn_id"),
                    uuid(rs, "task_id"),
                    rs.getInt("task_attempt"),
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
            uuid(rs, "target_turn_id"),
            uuid(rs, "target_task_id"),
            rs.getInt("task_attempt"),
            TurnInputKind.valueOf(rs.getString("input_kind")),
            rs.getString("content"),
            rs.getBoolean("trigger_turn"),
            InputStatus.valueOf(rs.getString("processing_status")),
            nullableInstant(rs, "claimed_at"),
            nullableInstant(rs, "applied_at"),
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
    private final MySqlRolloutAppender rolloutAppender;
    /**
     * 创建 MySQL 状态存储，并校验 JDBC 与事务模板依赖。
     */
    public MySqlAgentStateStore(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.transactionTemplate = Objects.requireNonNull(
                transactionTemplate,
                "transactionTemplate must not be null"
        );
        this.rolloutAppender = new MySqlRolloutAppender(jdbcTemplate);
    }
    /**
     * 创建新的持久化 Agent Thread。
     */
    @Override
    public AgentThread createThread(
            UUID threadId,
            TenantRef tenantRef,
            ModelRef modelRef,
            WorkspaceRef workspaceRef,
            Instant now
    ) {
        AgentThread created = AgentThread.create(
                threadId,
                tenantRef,
                modelRef,
                workspaceRef,
                now
        );
        AgentThread committed = transactionTemplate.execute(status -> {
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_thread(
                        id, tenant_id, provider_id, model_id, workspace_id, working_directory,
                        status, version, rollout_mode, rollout_head_sequence,
                        history_revision, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, 0, 'EVENT_LOG', 0, 0, ?, ?)
                    """,
                    threadId.toString(),
                    tenantRef.value(),
                    modelRef.providerId(),
                    modelRef.modelId(),
                    workspaceRef.workspaceId(),
                    workspaceRef.workingDirectory(),
                    ThreadStatus.CREATED.name(),
                    timestamp(now),
                    timestamp(now)
            );
            // 新 Thread 的第一条 canonical 事实必须是 Session Meta。载荷使用稳定编码，
            // 不包含 API Key、Prompt 或宿主机绝对路径。
            rolloutAppender.appendProjectionRecord(
                    threadId,
                    new RolloutRecordDraft(
                            UUID.randomUUID(),
                            null,
                            null,
                            null,
                            null,
                            0,
                            RolloutRecordType.SESSION_META,
                            1,
                            StableRolloutPayload.of(
                                    "session.meta",
                                    1,
                                    stableFields(
                                            modelRef.providerId(),
                                            modelRef.modelId(),
                                            workspaceRef.workspaceId(),
                                            workspaceRef.workingDirectory()
                                    )
                            ),
                            now
                    )
            );
            return created;
        });
        if (committed == null) {
            throw new IllegalStateException("Thread creation transaction returned no result");
        }
        return committed;
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public Optional<AgentThread> findThread(UUID threadId) {
        return first(jdbcTemplate.query(
                """
                SELECT id, tenant_id, provider_id, model_id, workspace_id, working_directory,
                       status, version, created_at, updated_at
                FROM agent_thread
                WHERE id = ?
                """,
                THREAD_MAPPER,
                threadId.toString()
        ));
    }

    /**
     * 在数据库中应用租户条件并按最近活动顺序返回有界 Thread。
     */
    @Override
    public List<AgentThread> listThreads(TenantRef tenantRef, int limit) {
        Objects.requireNonNull(tenantRef, "tenantRef 不能为空");
        if (limit < 1 || limit > 200) {
            throw new IllegalArgumentException("limit 必须位于 1 到 200");
        }
        return jdbcTemplate.query(
                """
                SELECT id, tenant_id, provider_id, model_id, workspace_id,
                       working_directory, status, version, created_at, updated_at
                FROM agent_thread
                WHERE tenant_id = ?
                ORDER BY updated_at DESC, id DESC
                LIMIT ?
                """,
                THREAD_MAPPER,
                tenantRef.value(),
                limit
        );
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public Optional<AgentTurn> findTurn(UUID turnId) {
        return first(jdbcTemplate.query(
                """
                SELECT id, thread_id, sequence_no, status, input_kind, user_input,
                       created_at, updated_at
                FROM agent_turn
                WHERE id = ?
                """,
                TURN_MAPPER,
                turnId.toString()
        ));
    }

    /** 在数据库中截取最近 Turn，再恢复为会话阅读顺序。 */
    @Override
    public List<AgentTurn> listTurns(UUID threadId, int limit) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        if (limit < 1 || limit > 500) {
            throw new IllegalArgumentException("limit 必须位于 1 到 500");
        }
        return jdbcTemplate.query(
                """
                SELECT id, thread_id, sequence_no, status, input_kind, user_input,
                       created_at, updated_at
                FROM (
                    SELECT id, thread_id, sequence_no, status, input_kind, user_input,
                           created_at, updated_at
                    FROM agent_turn
                    WHERE thread_id = ?
                    ORDER BY sequence_no DESC
                    LIMIT ?
                ) recent_turn
                ORDER BY sequence_no ASC
                """,
                TURN_MAPPER,
                threadId.toString(),
                limit
        );
    }
    /** 在已建立外层事务边界后插入新的 Task 聚合。 */
    private AgentTask insertTaskInternal(AgentTask task) {
        jdbcTemplate.update(
                """
                INSERT INTO agent_task(
                    id, thread_id, turn_id, task_kind, status, provider_id, model_id,
                    model_protocol, model_base_instructions,
                    model_function_tools, model_parallel_tool_calls,
                    model_strict_tool_schema, model_reasoning_state_replay,
                    model_protocol_profile_fingerprint, model_provider_route_fingerprint,
                    max_steps, max_output_tokens, parallel_tool_calls,
                    configuration_fingerprint,
                    attempt, last_completed_step, lease_owner, lease_expires_at,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                task.id().toString(),
                task.threadId().toString(),
                task.turnId().toString(),
                task.kind().name(),
                task.status().name(),
                task.modelRef().providerId(),
                task.modelRef().modelId(),
                task.modelSnapshot().protocolName(),
                task.modelSnapshot().baseInstructions(),
                task.modelSnapshot().functionTools(),
                task.modelSnapshot().parallelToolCalls(),
                task.modelSnapshot().strictToolSchema(),
                task.modelSnapshot().reasoningStateReplay(),
                task.modelSnapshot().protocolProfileFingerprint(),
                task.modelSnapshot().providerRouteFingerprint(),
                task.maxSteps(),
                task.maxOutputTokens(),
                task.parallelToolCalls(),
                task.configurationFingerprint(),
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
     * 在 Thread 行锁内创建唯一活动 Turn、Task 和初始生命周期事件。
     *
     * <p>{@code agent_thread.active_task_id} 是跨 JVM 的 Active Turn 槽位。活动任务判断、
     * Turn 序号分配、Task 插入和初始生命周期 Item 均在同一事务提交，任何一步失败都会整体回滚。
     * 首条模型可见历史由真实采样 Step 通过 {@code prepareModelStep} 写入，避免任务创建阶段
     * 预先捕获尚未实际使用的世界状态。
     * 槽位已占用属于正常并发裁决，使用 {@link ActiveTaskConflictException} 明确返回；
     * 其他数据库异常保持原类型。</p>
     */
    @Override
    public AgentTask createActiveTask(ActiveTaskCreation creation) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = creation.task();
            lockThread(task.threadId());
            String activeTaskId = jdbcTemplate.queryForObject(
                    "SELECT active_task_id FROM agent_thread WHERE id = ?",
                    String.class,
                    task.threadId().toString()
            );
            Optional<AgentTask> active = findActiveTaskForThread(task.threadId());
            if (activeTaskId != null || active.isPresent()) {
                // 行锁内观察到活动槽位占用属于正常并发裁决。使用明确异常类型返回，
                // 不能让上层解析 MySQL/约束异常文本来决定是否转为 Steer。
                UUID winnerTaskId = activeTaskId == null
                        ? active.orElseThrow().id()
                        : UUID.fromString(activeTaskId);
                throw new ActiveTaskConflictException(task.threadId(), winnerTaskId);
            }

            Long current = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(MAX(sequence_no), 0) FROM agent_turn WHERE thread_id = ?",
                    Long.class,
                    task.threadId().toString()
            );
            long turnSequence = (current == null ? 0L : current) + 1L;
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_turn(
                        id, thread_id, sequence_no, status, input_kind, user_input,
                        created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    task.turnId().toString(),
                    task.threadId().toString(),
                    turnSequence,
                    TurnStatus.QUEUED.name(),
                    creation.inputKind().name(),
                    creation.userInput(),
                    timestamp(creation.createdAt()),
                    timestamp(creation.createdAt())
            );
            insertTaskInternal(task);
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_thread
                    SET active_task_id = ?, version = version + 1, updated_at = ?
                    WHERE id = ? AND active_task_id IS NULL
                    """,
                    task.id().toString(),
                    timestamp(creation.createdAt()),
                    task.threadId().toString()
            ), "thread active task", task.threadId());

            insertItem(task, null, task.attempt(), creation.userMessageItem());
            insertItem(task, null, task.attempt(), creation.taskQueuedItem());
            return task;
        }), "create active task");
    }
    /**
     * 查询符合条件的持久化对象；未命中时返回空结果。
     */
    @Override
    public Optional<AgentTask> findTask(UUID taskId) {
        return first(jdbcTemplate.query(taskSelect() + " WHERE id = ?", TASK_MAPPER, taskId.toString()));
    }

    /**
     * 查询 Thread 最近创建的 Task，供后提交生命周期扩展在进程重启后恢复对账。
     *
     * <p>{@code id DESC} 是创建时间相同时的确定性并列条件；该查询不会把终态任务过滤掉。</p>
     */
    @Override
    public Optional<AgentTask> findLatestTaskForThread(UUID threadId) {
        return first(jdbcTemplate.query(
                taskSelect() + """
                 WHERE thread_id = ?
                 ORDER BY created_at DESC, id DESC
                 LIMIT 1
                """,
                TASK_MAPPER,
                threadId.toString()
        ));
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
     * 同时校验状态与 task attempt，阻止租约失效的旧执行器继续写任务状态。
     */
    @Override
    public boolean compareAndSetTaskStatus(
            UUID taskId,
            int expectedTaskAttempt,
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
        arguments.add(expectedTaskAttempt);
        expected.stream().sorted(Comparator.comparing(Enum::name))
                .map(Enum::name)
                .forEach(arguments::add);
        return jdbcTemplate.update(
                "UPDATE agent_task SET status = ?, updated_at = ? "
                        + "WHERE id = ? AND attempt = ? AND status IN ("
                        + placeholders(expected.size()) + ")",
                arguments.toArray()
        ) == 1;
    }

    /**
     * 在一个 InnoDB 事务中迁移中断状态并追加唯一取消请求 Item。
     *
     * <p>Codex 的可确认语义是中断请求幂等、先通知任务取消，再统一发送 Turn 中断终态；
     * Task→Thread 行锁、task attempt fencing 与多表事务属于 Infinity 的多 JVM/MySQL 适配。</p>
     */
    @Override
    public TaskInterruptionOutcome requestTaskInterruption(TaskInterruptionRequest request) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(request.taskId()).orElse(null);
            if (task == null || task.attempt() != request.expectedTaskAttempt()) {
                return TaskInterruptionOutcome.LOST_RACE;
            }

            // 与 Steer 和终态收口保持 Task→Thread 加锁顺序，使输入、中断和完成只形成
            // 一种数据库顺序，避免跨 JVM 循环等待和半完成聚合。
            lockThread(task.threadId());
            if (task.status() == TaskStatus.INTERRUPTING) {
                return TaskInterruptionOutcome.ALREADY_REQUESTED;
            }
            if (!INTERRUPTIBLE_TASK_STATUSES.contains(task.status())) {
                return TaskInterruptionOutcome.LOST_RACE;
            }

            int updated = jdbcTemplate.update(
                    "UPDATE agent_task SET status = 'INTERRUPTING', updated_at = ? "
                            + "WHERE id = ? AND attempt = ? AND status = ?",
                    timestamp(request.requestedAt()),
                    task.id().toString(),
                    request.expectedTaskAttempt(),
                    task.status().name()
            );
            if (updated != 1) {
                return TaskInterruptionOutcome.LOST_RACE;
            }

            // Item 插入失败会回滚前面的状态更新；不会暴露只有 INTERRUPTING、没有审计
            // 事实的跨事务窗口。任务行锁同时让重复请求只能观察首次提交结果。
            insertItem(
                    task.withStatus(TaskStatus.INTERRUPTING, request.requestedAt()),
                    null,
                    request.expectedTaskAttempt(),
                    request.cancellationRequestedItem()
            );
            return TaskInterruptionOutcome.REQUESTED;
        }), "requestTaskInterruption");
    }

    /**
     * 在一个事务中启动 Task 聚合并追加启动事件。
     */
    @Override
    public boolean startTaskAttempt(
            UUID taskId,
            int expectedTaskAttempt,
            Set<TaskStatus> expectedStatuses,
            ItemWrite taskStartedItem,
            ItemWrite turnStartedItem,
            Instant now
    ) {
        return Boolean.TRUE.equals(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(taskId).orElse(null);
            if (task == null || task.attempt() != expectedTaskAttempt
                    || !expectedStatuses.contains(task.status())) {
                return false;
            }
            lockThread(task.threadId());
            int updated = jdbcTemplate.update(
                    "UPDATE agent_task SET status = 'RUNNING', updated_at = ? "
                            + "WHERE id = ? AND attempt = ? AND status IN ("
                            + placeholders(expectedStatuses.size()) + ")",
                    startTaskArguments(now, taskId, expectedTaskAttempt, expectedStatuses)
            );
            if (updated != 1) {
                return false;
            }
            requireSingleRow(jdbcTemplate.update(
                    "UPDATE agent_turn SET status = 'RUNNING', updated_at = ? WHERE id = ?",
                    timestamp(now), task.turnId().toString()
            ), "turn", task.turnId());
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_thread
                    SET status = 'RUNNING', version = version + 1, updated_at = ?
                    WHERE id = ? AND active_task_id = ?
                    """,
                    timestamp(now), task.threadId().toString(), task.id().toString()
            ), "thread", task.threadId());
            insertItem(task, null, expectedTaskAttempt, taskStartedItem);
            insertItem(task, null, expectedTaskAttempt, turnStartedItem);
            return true;
        }));
    }
    /**
     * 原子完成 Step、推进任务进度并追加完成事件。
     */
    @Override
    public boolean completeStep(
            AgentStep completedStep,
            int expectedTaskAttempt,
            ItemWrite completedItem,
            Instant now
    ) {
        return Boolean.TRUE.equals(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(completedStep.taskId()).orElse(null);
            if (task == null || task.attempt() != expectedTaskAttempt
                    || task.status().isTerminal()) {
                return false;
            }
            int stepUpdated = jdbcTemplate.update(
                    """
                    UPDATE agent_step
                    SET status = 'COMPLETED', updated_at = ?
                    WHERE id = ? AND task_id = ? AND task_attempt = ?
                      AND status NOT IN ('COMPLETED', 'FAILED', 'ABORTED')
                    """,
                    timestamp(completedStep.updatedAt()),
                    completedStep.id().toString(),
                    completedStep.taskId().toString(),
                    completedStep.taskAttempt()
            );
            if (stepUpdated != 1) {
                return false;
            }
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_task
                    SET last_completed_step = GREATEST(last_completed_step, ?), updated_at = ?
                    WHERE id = ? AND attempt = ?
                      AND status NOT IN ('COMPLETED', 'ABORTED', 'RECONCILIATION_REQUIRED',
                                         'FAILED', 'CANCELLED')
                    """,
                    completedStep.sequence(), timestamp(now), completedStep.taskId().toString(),
                    expectedTaskAttempt
            ), "task", completedStep.taskId());
            insertItem(task, completedStep.id(), expectedTaskAttempt, completedItem);
            return true;
        }));
    }

    /**
     * 在一个 InnoDB 事务中提交全部 Tool Result、完成 Step 并推进任务进度。
     */
    @Override
    public boolean commitToolObservationBatch(ToolObservationBatch batch) {
        return Boolean.TRUE.equals(transactionTemplate.execute(transactionStatus -> {
            AgentStep completedStep = batch.completedStep();
            AgentTask task = lockTask(completedStep.taskId()).orElse(null);
            if (task == null || task.attempt() != batch.expectedTaskAttempt()
                    || task.status().isTerminal()) {
                return false;
            }
            List<AgentStep> matched = jdbcTemplate.query(
                    stepSelect() + " WHERE id = ? AND task_id = ? AND task_attempt = ? FOR UPDATE",
                    STEP_MAPPER,
                    completedStep.id().toString(),
                    completedStep.taskId().toString(),
                    completedStep.taskAttempt()
            );
            if (matched.size() != 1) {
                return false;
            }
            AgentStep current = matched.getFirst();
            validateToolObservationBatch(batch, current);
            List<TranscriptEntry> existing = jdbcTemplate.query(
                    transcriptSelect()
                            + " WHERE step_id = ? AND entry_type = 'TOOL_RESULT' ORDER BY sequence_no",
                    TRANSCRIPT_MAPPER,
                    completedStep.id().toString()
            );
            if (current.status() == StepStatus.COMPLETED) {
                return observationsMatch(batch.observations(), existing);
            }
            if (current.status() != StepStatus.TOOLS_RUNNING) {
                return false;
            }
            if (!existing.isEmpty()) {
                // 旧版逐条写入可能留下半批次。不能在无法证明顺序与完整性的情况下
                // 静默补写；事务回滚后由恢复路径显式报告数据一致性问题。
                throw new IllegalStateException("Step contains a partial tool observation batch");
            }

            for (TranscriptWrite observation : batch.observations()) {
                insertTranscript(
                        task,
                        completedStep.id(),
                        batch.expectedTaskAttempt(),
                        observation
                );
            }
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_step
                    SET status = 'COMPLETED', updated_at = ?
                    WHERE id = ? AND task_id = ? AND task_attempt = ? AND status = 'TOOLS_RUNNING'
                    """,
                    timestamp(completedStep.updatedAt()),
                    completedStep.id().toString(),
                    completedStep.taskId().toString(),
                    completedStep.taskAttempt()
            ), "step", completedStep.id());
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_task
                    SET last_completed_step = GREATEST(last_completed_step, ?), updated_at = ?
                    WHERE id = ? AND attempt = ?
                      AND status NOT IN ('COMPLETED', 'ABORTED', 'RECONCILIATION_REQUIRED',
                                         'FAILED', 'CANCELLED')
                    """,
                    completedStep.sequence(), timestamp(batch.committedAt()),
                    completedStep.taskId().toString(), batch.expectedTaskAttempt()
            ), "task", completedStep.taskId());
            insertItem(
                    task,
                    completedStep.id(),
                    batch.expectedTaskAttempt(),
                    batch.completedItem()
            );
            return true;
        }));
    }

    /**
     * 在 Task 与 Thread 行锁保护下原子完成 FINAL_READY Step，并裁决成功终态或继续 Steer。
     */
    @Override
    public TaskFinalizationOutcome finalizeFinalResponse(
            FinalResponseFinalization finalization
    ) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(finalization.taskId()).orElse(null);
            if (task == null
                    || task.attempt() != finalization.expectedTaskAttempt()
                    || task.status() != TaskStatus.RUNNING) {
                return TaskFinalizationOutcome.LOST_RACE;
            }

            // Steer 入队和最终响应收口采用相同的 Task→Thread 加锁顺序。获得 Thread
            // 锁后，本事务观察到的 pending input 判定会一直稳定到提交。
            lockThread(task.threadId());
            List<AgentStep> matched = jdbcTemplate.query(
                    stepSelect()
                            + " WHERE id = ? AND task_id = ? AND task_attempt = ? FOR UPDATE",
                    STEP_MAPPER,
                    finalization.finalStepId().toString(),
                    task.id().toString(),
                    finalization.expectedTaskAttempt()
            );
            if (matched.size() != 1 || matched.getFirst().status() != StepStatus.FINAL_READY) {
                return TaskFinalizationOutcome.LOST_RACE;
            }
            AgentStep finalStep = matched.getFirst();

            // FINAL_READY 已经证明模型响应批次完整持久化。Step、任务进度和完成事件
            // 必须先在本事务中一起提交；即使存在晚到 Steer，也不能留下待恢复的旧 Step。
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_step
                    SET status = 'COMPLETED', updated_at = ?
                    WHERE id = ? AND task_id = ? AND task_attempt = ? AND status = 'FINAL_READY'
                    """,
                    timestamp(finalization.finalizedAt()),
                    finalStep.id().toString(),
                    task.id().toString(),
                    finalization.expectedTaskAttempt()
            ), "step", finalStep.id());
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_task
                    SET last_completed_step = GREATEST(last_completed_step, ?), updated_at = ?
                    WHERE id = ? AND attempt = ? AND status = 'RUNNING'
                    """,
                    finalStep.sequence(),
                    timestamp(finalization.finalizedAt()),
                    task.id().toString(),
                    finalization.expectedTaskAttempt()
            ), "task", task.id());
            insertItem(
                    task,
                    finalStep.id(),
                    finalization.expectedTaskAttempt(),
                    finalization.stepCompletedItem()
            );

            Integer pendingCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*) FROM agent_input_queue
                    WHERE target_task_id = ? AND processing_status IN ('PENDING', 'CLAIMED')
                    """,
                    Integer.class,
                    task.id().toString()
            );
            if (pendingCount != null && pendingCount > 0) {
                return TaskFinalizationOutcome.INPUT_PENDING;
            }

            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_task SET status = 'COMPLETED', updated_at = ?
                    WHERE id = ? AND attempt = ? AND status = 'RUNNING'
                    """,
                    timestamp(finalization.finalizedAt()),
                    task.id().toString(),
                    finalization.expectedTaskAttempt()
            ), "task", task.id());
            requireSingleRow(jdbcTemplate.update(
                    "UPDATE agent_turn SET status = 'COMPLETED', updated_at = ? WHERE id = ?",
                    timestamp(finalization.finalizedAt()),
                    task.turnId().toString()
            ), "turn", task.turnId());
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_thread
                    SET status = 'IDLE', active_task_id = NULL,
                        version = version + 1, updated_at = ?
                    WHERE id = ? AND active_task_id = ?
                    """,
                    timestamp(finalization.finalizedAt()),
                    task.threadId().toString(),
                    task.id().toString()
            ), "thread", task.threadId());
            insertItem(
                    task,
                    null,
                    finalization.expectedTaskAttempt(),
                    finalization.turnCompletedItem()
            );
            return TaskFinalizationOutcome.FINALIZED;
        }), "原子收口最终响应聚合");
    }
    /**
     * 在 Thread 行锁内同时校验 attempt 后获取租约。
     */
    @Override
    public boolean tryAcquireTaskLease(
            UUID taskId,
            int expectedTaskAttempt,
            String owner,
            Instant now,
            Instant expiresAt
    ) {
        Boolean acquired = transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(taskId).orElse(null);
            if (task == null || task.attempt() != expectedTaskAttempt || task.status().isTerminal()) {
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
            return jdbcTemplate.update(
                    """
                    UPDATE agent_task
                    SET lease_owner = ?, lease_expires_at = ?, updated_at = ?
                    WHERE id = ? AND attempt = ?
                      AND status NOT IN ('COMPLETED', 'ABORTED', 'RECONCILIATION_REQUIRED',
                                         'FAILED', 'CANCELLED')
                    """,
                    owner, timestamp(expiresAt), timestamp(now), taskId.toString(),
                    expectedTaskAttempt
            ) == 1;
        });
        return Boolean.TRUE.equals(acquired);
    }
    /**
     * 仅为仍匹配当前 attempt 的 Lease Owner 续期。
     */
    @Override
    public boolean renewTaskLease(
            UUID taskId,
            int expectedTaskAttempt,
            String owner,
            Instant now,
            Instant expiresAt
    ) {
        return jdbcTemplate.update(
                """
                UPDATE agent_task
                SET lease_expires_at = ?, updated_at = ?
                WHERE id = ? AND attempt = ? AND lease_owner = ?
                  AND status NOT IN ('COMPLETED', 'ABORTED', 'RECONCILIATION_REQUIRED',
                                     'FAILED', 'CANCELLED')
                """,
                timestamp(expiresAt), timestamp(now), taskId.toString(), expectedTaskAttempt, owner
        ) == 1;
    }
    /**
     * 仅释放仍属于指定 attempt 的租约，旧执行器不能清除新租约。
     */
    @Override
    public void releaseTaskLease(
            UUID taskId,
            int expectedTaskAttempt,
            String owner,
            Instant now
    ) {
        jdbcTemplate.update(
                """
                UPDATE agent_task
                SET lease_owner = NULL, lease_expires_at = NULL, updated_at = ?
                WHERE id = ? AND attempt = ? AND lease_owner = ?
                """,
                timestamp(now), taskId.toString(), expectedTaskAttempt, owner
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
     * 在单一事务内接管 Task、未完成 Step、Tool Ledger、Turn、Thread 与恢复事件。
     *
     * <p>该事务是 Infinity 面向多 JVM/MySQL 部署的工程适配。任何校验或写入失败都会整体
     * 回滚，调用方不能再通过逐表补写完成恢复。</p>
     */
    @Override
    public Optional<AgentTask> beginTaskRecovery(
            UUID taskId,
            int expectedAttempt,
            String leaseOwner,
            Instant now,
            Instant leaseExpiresAt,
            ItemWrite recoveryStartedItem
    ) {
        Objects.requireNonNull(recoveryStartedItem, "recoveryStartedItem must not be null");
        if (recoveryStartedItem.type() != AgentItemType.RECOVERY_STARTED) {
            throw new IllegalArgumentException(
                    "Recovery claim item must be RECOVERY_STARTED"
            );
        }
        Optional<AgentTask> claimed = requiredTransactionResult(
                transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(taskId).orElse(null);
            if (task == null
                    || task.attempt() != expectedAttempt
                    || !task.status().mayNeedRestartRecovery()
                    || task.status() == TaskStatus.INTERRUPTING
                    || task.hasLiveLease(now)) {
                return Optional.<AgentTask>empty();
            }
            lockThread(task.threadId());
            String activeTaskId = jdbcTemplate.queryForObject(
                    "SELECT active_task_id FROM agent_thread WHERE id = ?",
                    String.class,
                    task.threadId().toString()
            );
            if (!task.id().toString().equals(activeTaskId)) {
                return Optional.<AgentTask>empty();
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
            if (updated != 1) {
                return Optional.<AgentTask>empty();
            }

            // Task attempt、未完成 Step 与该 Step 的整批工具账本必须在同一事务接管。
            // 新 attempt 接管后，旧 Lease Owner 即使晚到也无法通过 task_attempt fencing。
            jdbcTemplate.update(
                    """
                    UPDATE agent_tool_execution tool_record
                    JOIN agent_step step_record ON step_record.id = tool_record.step_id
                    SET tool_record.task_attempt = ?,
                        tool_record.success = CASE
                            WHEN tool_record.status = 'RUNNING' THEN NULL
                            ELSE tool_record.success
                        END,
                        tool_record.error_code = CASE
                            WHEN tool_record.status = 'RUNNING' THEN 'PROCESS_RESTART'
                            ELSE tool_record.error_code
                        END,
                        tool_record.error_message = CASE
                            WHEN tool_record.status = 'RUNNING'
                                THEN 'Tool was running when its lease expired'
                            ELSE tool_record.error_message
                        END,
                        tool_record.failure_kind = CASE
                            WHEN tool_record.status = 'RUNNING' THEN 'FATAL'
                            ELSE tool_record.failure_kind
                        END,
                        tool_record.status = CASE
                            WHEN tool_record.status = 'RUNNING' THEN 'UNKNOWN'
                            ELSE tool_record.status
                        END,
                        tool_record.updated_at = ?
                    WHERE step_record.task_id = ?
                      AND step_record.task_attempt = ?
                      AND step_record.status NOT IN ('COMPLETED', 'FAILED', 'ABORTED')
                      AND tool_record.task_attempt = ?
                    """,
                    recovering.attempt(),
                    timestamp(now),
                    taskId.toString(),
                    expectedAttempt,
                    expectedAttempt
            );
            jdbcTemplate.update(
                    """
                    UPDATE agent_step
                    SET task_attempt = ?, updated_at = ?
                    WHERE task_id = ? AND task_attempt = ?
                      AND status NOT IN ('COMPLETED', 'FAILED', 'ABORTED')
                    """,
                    recovering.attempt(),
                    timestamp(now),
                    taskId.toString(),
                    expectedAttempt
            );
            requireSingleRow(jdbcTemplate.update(
                    "UPDATE agent_turn SET status = 'RECOVERING', updated_at = ? "
                            + "WHERE id = ? AND thread_id = ?",
                    timestamp(now),
                    recovering.turnId().toString(),
                    recovering.threadId().toString()
            ), "turn", recovering.turnId());
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_thread
                    SET status = 'RECOVERING', version = version + 1, updated_at = ?
                    WHERE id = ? AND active_task_id = ?
                    """,
                    timestamp(now),
                    recovering.threadId().toString(),
                    recovering.id().toString()
            ), "thread", recovering.threadId());
            insertItem(
                    recovering,
                    null,
                    recovering.attempt(),
                    recoveryStartedItem
            );
            return Optional.of(recovering);
        }), "begin task recovery");
        claimed.ifPresent(task -> LOGGER.info(
                "infinity.agent.store.recovery_claimed",
                AgentLogContext.task(task.threadId(), task.turnId(), task.id()),
                "attempt=" + task.attempt()
        ));
        return claimed;
    }
    /** 在已锁定 Task 且校验 attempt 后插入新的模型采样 Step。 */
    private AgentStep insertStepInternal(AgentStep step) {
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
     * 原子提交采样 Step、不可变世界状态和上下文变化历史。
     */
    @Override
    public boolean prepareModelStep(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            int expectedTaskAttempt,
            ModelStepPreparation preparation
    ) {
        return Boolean.TRUE.equals(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(taskId).orElse(null);
            AgentStep step = preparation.step();
            if (!matchesAttempt(task, threadId, turnId, null, expectedTaskAttempt)
                    || !step.taskId().equals(taskId)
                    || step.taskAttempt() != expectedTaskAttempt) {
                return false;
            }
            insertStepInternal(step);
            saveWorldStateSnapshotInternal(
                    threadId, turnId, taskId, step.id(), preparation.worldState(),
                    preparation.preparedAt()
            );
            for (TranscriptWrite write : preparation.transcripts()) {
                insertTranscript(task, step.id(), expectedTaskAttempt, write);
            }
            for (ItemWrite write : preparation.items()) {
                insertItem(task, step.id(), expectedTaskAttempt, write);
            }
            return true;
        }));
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
     * 通过 Task 行上的当前 attempt 对 Step 更新进行 fencing。
     */
    @Override
    public boolean saveStep(AgentStep step, int expectedTaskAttempt) {
        return jdbcTemplate.update(
                """
                UPDATE agent_step
                SET status = ?, snapshot_fingerprint = ?, tool_catalog_hash = ?,
                    world_state_hash = ?, workspace_revision = ?, updated_at = ?
                WHERE id = ? AND task_id = ? AND task_attempt = ?
                  AND EXISTS (
                      SELECT 1 FROM agent_task
                      WHERE id = ? AND attempt = ?
                  )
                """,
                step.status().name(),
                step.snapshotFingerprint(),
                step.toolCatalogHash(),
                step.worldStateHash(),
                step.workspaceRevision(),
                timestamp(step.updatedAt()),
                step.id().toString(),
                step.taskId().toString(),
                step.taskAttempt(),
                step.taskId().toString(),
                expectedTaskAttempt
        ) == 1;
    }

    /**
     * 原子提交完整模型输出批次，并在提交完成后开放工具派发。
     */
    @Override
    public boolean persistModelOutputBatch(ModelOutputBatch batch) {
        return Boolean.TRUE.equals(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(batch.taskId()).orElse(null);
            if (task == null || task.attempt() != batch.expectedTaskAttempt()
                    || task.status().isTerminal()) {
                return false;
            }
            List<AgentStep> matched = jdbcTemplate.query(
                    stepSelect() + " WHERE id = ? AND task_id = ? AND task_attempt = ? FOR UPDATE",
                    STEP_MAPPER,
                    batch.stepId().toString(),
                    batch.taskId().toString(),
                    batch.expectedTaskAttempt()
            );
            if (matched.size() != 1 || matched.getFirst().status() != batch.expectedStepStatus()) {
                return false;
            }
            for (TranscriptWrite write : batch.transcripts()) {
                insertTranscript(task, batch.stepId(), batch.expectedTaskAttempt(), write);
            }
            for (ItemWrite write : batch.items()) {
                insertItem(task, batch.stepId(), batch.expectedTaskAttempt(), write);
            }
            return jdbcTemplate.update(
                    """
                    UPDATE agent_step
                    SET status = ?, updated_at = ?
                    WHERE id = ? AND task_id = ? AND task_attempt = ? AND status = ?
                    """,
                    batch.completedBatchStatus().name(),
                    timestamp(batch.completedAt()),
                    batch.stepId().toString(),
                    batch.taskId().toString(),
                    batch.expectedTaskAttempt(),
                    batch.expectedStepStatus().name()
            ) == 1;
        }));
    }

    /**
     * 在单一 MySQL 事务中提交非正常模型响应并终结完整任务聚合。
     *
     * <p>Task 与 Thread 行锁先确定当前活动执行者，随后写入安全完成项、关闭 Step、
     * 终结 Task/Turn/Thread 并追加 ERROR 事件。事务任一步失败都会整体回滚，因此不存在
     * “Step 已失败但 Task 仍可被恢复器重新采样”的持久化窗口。</p>
     */
    @Override
    public TaskFinalizationOutcome finalizeModelResponseFailure(
            ModelResponseFailureFinalization finalization
    ) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(finalization.taskId()).orElse(null);
            if (task == null
                    || task.attempt() != finalization.expectedTaskAttempt()
                    || task.status() != TaskStatus.RUNNING) {
                return TaskFinalizationOutcome.LOST_RACE;
            }
            lockThread(task.threadId());
            List<AgentStep> matched = jdbcTemplate.query(
                    stepSelect() + " WHERE id = ? AND task_id = ? AND task_attempt = ? FOR UPDATE",
                    STEP_MAPPER,
                    finalization.stepId().toString(),
                    task.id().toString(),
                    finalization.expectedTaskAttempt()
            );
            if (matched.size() != 1
                    || matched.getFirst().status() != finalization.expectedStepStatus()) {
                return TaskFinalizationOutcome.LOST_RACE;
            }
            for (TranscriptWrite write : finalization.transcripts()) {
                insertTranscript(
                        task,
                        finalization.stepId(),
                        finalization.expectedTaskAttempt(),
                        write
                );
            }
            for (ItemWrite write : finalization.items()) {
                insertItem(
                        task,
                        finalization.stepId(),
                        finalization.expectedTaskAttempt(),
                        write
                );
            }
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_step
                    SET status = 'FAILED', updated_at = ?
                    WHERE id = ? AND task_id = ? AND task_attempt = ? AND status = ?
                    """,
                    timestamp(finalization.finalizedAt()),
                    finalization.stepId().toString(),
                    task.id().toString(),
                    finalization.expectedTaskAttempt(),
                    finalization.expectedStepStatus().name()
            ), "step", finalization.stepId());
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_task
                    SET status = 'FAILED', lease_owner = NULL, lease_expires_at = NULL,
                        updated_at = ?
                    WHERE id = ? AND attempt = ? AND status = 'RUNNING'
                    """,
                    timestamp(finalization.finalizedAt()),
                    task.id().toString(),
                    finalization.expectedTaskAttempt()
            ), "task", task.id());
            requireSingleRow(jdbcTemplate.update(
                    "UPDATE agent_turn SET status = 'FAILED', updated_at = ? WHERE id = ?",
                    timestamp(finalization.finalizedAt()),
                    task.turnId().toString()
            ), "turn", task.turnId());
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_thread
                    SET status = 'FAILED', active_task_id = NULL,
                        version = version + 1, updated_at = ?
                    WHERE id = ? AND active_task_id = ?
                    """,
                    timestamp(finalization.finalizedAt()),
                    task.threadId().toString(),
                    task.id().toString()
            ), "thread", task.threadId());
            insertItem(
                    task,
                    finalization.stepId(),
                    finalization.expectedTaskAttempt(),
                    finalization.failureItem()
            );
            return TaskFinalizationOutcome.FINALIZED;
        }), "finalize terminated model response");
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
    private void saveWorldStateSnapshotInternal(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            WorldStateSnapshot snapshot,
            Instant now
    ) {
        Objects.requireNonNull(snapshot, "snapshot 不能为空");
        requiredTransactionResult(transactionTemplate.execute(status -> {
            AgentTask task = lockTask(taskId).orElse(null);
            AgentStep step = findStep(stepId).orElse(null);
            if (task == null || step == null || task.attempt() != step.taskAttempt()
                    || !task.threadId().equals(threadId) || !task.turnId().equals(turnId)) {
                throw new IllegalStateException("Stale task attempt cannot save world state: " + stepId);
            }
            List<String> existing = jdbcTemplate.query(
                    """
                    SELECT CONCAT_WS('|', thread_id, turn_id, task_id, workspace_revision, snapshot_hash)
                    FROM agent_context_snapshot
                    WHERE step_id = ?
                    FOR UPDATE
                    """,
                    (rs, rowNum) -> rs.getString(1),
                    stepId.toString()
            );
            String expectedIdentity = String.join(
                    "|", threadId.toString(), turnId.toString(), taskId.toString(),
                    snapshot.workspaceRevision(), snapshot.hash()
            );
            if (!existing.isEmpty()) {
                if (!expectedIdentity.equals(existing.getFirst())) {
                    throw new IllegalStateException("World state snapshot is immutable: " + stepId);
                }
                return Boolean.TRUE;
            }
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_context_snapshot(
                        step_id, thread_id, turn_id, task_id, workspace_revision,
                        snapshot_hash, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    stepId.toString(),
                    threadId.toString(),
                    turnId.toString(),
                    taskId.toString(),
                    snapshot.workspaceRevision(),
                    snapshot.hash(),
                    timestamp(now)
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
     * 锁定任务并校验 attempt 后追加 Transcript。
     */
    @Override
    public Optional<TranscriptEntry> appendTranscript(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            int expectedTaskAttempt,
            TranscriptEntryType type,
            String callId,
            String toolName,
            Boolean success,
            String content,
            Instant now
    ) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(taskId).orElse(null);
            if (!matchesAttempt(task, threadId, turnId, stepId, expectedTaskAttempt)) {
                return Optional.<TranscriptEntry>empty();
            }
            return Optional.of(insertTranscript(
                    task,
                    stepId,
                    expectedTaskAttempt,
                    new TranscriptWrite(
                            publicId, type, callId, toolName, success, content, now
                    )
            ));
        }), "append fenced transcript");
    }
    /**
     * 按照稳定顺序返回符合条件的持久化对象列表。
     */
    @Override
    public List<TranscriptEntry> listThreadTranscript(UUID threadId) {
        List<TranscriptEntry> visible = new ArrayList<>();
        findLatest(threadId).ifPresent(compaction -> visible.add(new TranscriptEntry(
                compaction.compactedThroughSequence(),
                compaction.compactionId(),
                compaction.threadId(),
                compaction.turnId(),
                compaction.taskId(),
                null,
                TranscriptEntryType.CONTEXT,
                null,
                null,
                null,
                "<context-compaction>\n" + compaction.summary()
                        + "\n</context-compaction>",
                compaction.installedAt()
        )));
        visible.addAll(jdbcTemplate.query(
                transcriptSelect()
                        + " WHERE thread_id = ? AND history_visible = TRUE"
                        + " AND compaction_visible = TRUE ORDER BY sequence_no",
                TRANSCRIPT_MAPPER,
                threadId.toString()
        ));
        return List.copyOf(visible);
    }

    /**
     * 在 Thread 和 Task 行锁保护下安装压缩投影，竞争失败时不修改旧历史。
     */
    @Override
    public boolean install(CompactionRecord record) {
        Objects.requireNonNull(record, "record 不能为空");
        return Boolean.TRUE.equals(transactionTemplate.execute(status -> {
            AgentTask task = lockTask(record.taskId()).orElse(null);
            if (task == null || task.attempt() != record.taskAttempt()
                    || !task.threadId().equals(record.threadId())
                    || !task.turnId().equals(record.turnId())
                    || task.status().isTerminal()) {
                return false;
            }
            List<Long> heads = jdbcTemplate.query(
                    """
                    SELECT sequence_no AS visible_head
                    FROM agent_transcript
                    WHERE thread_id = ? AND history_visible = TRUE
                      AND compaction_visible = TRUE
                    ORDER BY sequence_no DESC
                    LIMIT 1
                    FOR UPDATE
                    """,
                    (rs, rowNum) -> rs.getLong("visible_head"),
                    record.threadId().toString()
            );
            long currentHead = heads.isEmpty() ? 0L : heads.getFirst();
            if (currentHead != record.visibleHead()) {
                return false;
            }
            int inserted = jdbcTemplate.update(
                    """
                    INSERT IGNORE INTO agent_context_compaction(
                        compaction_id, thread_id, turn_id, task_id, task_attempt,
                        compacted_through_sequence, visible_head, summary,
                        compaction_mode, installed_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    record.compactionId().toString(),
                    record.threadId().toString(),
                    record.turnId().toString(),
                    record.taskId().toString(),
                    record.taskAttempt(),
                    record.compactedThroughSequence(),
                    record.visibleHead(),
                    record.summary(),
                    record.mode().name(),
                    timestamp(record.installedAt())
            );
            if (inserted == 0) {
                return findLatest(record.threadId()).filter(record::equals).isPresent();
            }
            jdbcTemplate.update(
                    """
                    UPDATE agent_transcript
                    SET compaction_visible = FALSE
                    WHERE thread_id = ? AND sequence_no <= ?
                      AND history_visible = TRUE AND compaction_visible = TRUE
                    """,
                    record.threadId().toString(),
                    record.compactedThroughSequence()
            );
            rolloutAppender.appendProjectionRecord(
                    record.threadId(),
                    new RolloutRecordDraft(
                            record.compactionId(),
                            record.turnId(),
                            record.taskId(),
                            null,
                            null,
                            record.taskAttempt(),
                            RolloutRecordType.COMPACTED,
                            1,
                            StableRolloutPayload.of(
                                    "context.compaction",
                                    1,
                                    "through=" + record.compactedThroughSequence()
                                            + "\nhead=" + record.visibleHead()
                                            + "\nmode=" + record.mode().name()
                            ),
                            record.installedAt()
                    )
            );
            return true;
        }));
    }

    /** 查询 Thread 最新已安装的 Replacement History。 */
    @Override
    public Optional<CompactionRecord> findLatest(UUID threadId) {
        List<CompactionRecord> records = jdbcTemplate.query(
                """
                SELECT compaction_id, thread_id, turn_id, task_id, task_attempt,
                       compacted_through_sequence, visible_head, summary,
                       compaction_mode, installed_at
                FROM agent_context_compaction
                WHERE thread_id = ?
                ORDER BY installed_at DESC, compaction_id DESC
                LIMIT 1
                """,
                (rs, rowNum) -> new CompactionRecord(
                        uuid(rs, "compaction_id"),
                        uuid(rs, "thread_id"),
                        uuid(rs, "turn_id"),
                        uuid(rs, "task_id"),
                        rs.getInt("task_attempt"),
                        rs.getLong("compacted_through_sequence"),
                        rs.getLong("visible_head"),
                        rs.getString("summary"),
                        CompactionMode.valueOf(rs.getString("compaction_mode")),
                        instant(rs, "installed_at")
                ),
                threadId.toString()
        );
        return records.stream().findFirst();
    }
    /**
     * 按照稳定顺序返回符合条件的持久化对象列表。
     */
    @Override
    public List<TranscriptEntry> listTaskTranscript(UUID taskId) {
        return jdbcTemplate.query(
                transcriptSelect()
                        + " WHERE task_id = ? AND history_visible = TRUE ORDER BY sequence_no",
                TRANSCRIPT_MAPPER,
                taskId.toString()
        );
    }
    /**
     * 插入新的持久化记录，并返回数据库中的稳定表示。
     */
    @Override
    public ToolExecutionRecord insertToolExecution(ToolExecutionRecord execution) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(execution.taskId()).orElse(null);
            if (!matchesAttempt(
                    task,
                    execution.threadId(),
                    execution.turnId(),
                    execution.stepId(),
                    execution.taskAttempt()
            )) {
                throw new IllegalStateException(
                        "Stale task attempt cannot insert tool execution: " + execution.taskId()
                );
            }
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_tool_execution(
                        id, thread_id, turn_id, task_id, task_attempt, step_id, call_index,
                        call_id, tool_name, arguments_json, arguments_hash,
                        snapshot_fingerprint, workspace_revision, retry_mode, status,
                        attempt, success, output, error_code, error_message, failure_kind,
                        created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    toolExecutionArguments(execution)
            );
            rolloutAppender.appendProjectionRecord(
                    execution.threadId(),
                    toolExecutionRolloutDraft(execution, execution.id())
            );
            return execution;
        }), "insert fenced tool execution");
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
    /** 在已确认当前 Task attempt 后更新工具账本。 */
    private void updateToolExecutionInternal(ToolExecutionRecord execution) {
        requireSingleRow(jdbcTemplate.update(
                """
                UPDATE agent_tool_execution
                SET step_id = ?, call_index = ?, tool_name = ?, arguments_json = ?,
                    arguments_hash = ?, snapshot_fingerprint = ?, workspace_revision = ?,
                    retry_mode = ?, status = ?, attempt = ?, success = ?, output = ?,
                    error_code = ?, error_message = ?, failure_kind = ?, updated_at = ?
                WHERE id = ? AND task_attempt = ?
                  AND task_attempt = (SELECT attempt FROM agent_task WHERE id = ?)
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
                execution.id().toString(),
                execution.taskAttempt(),
                execution.taskId().toString()
        ), "tool execution", execution.id());
        rolloutAppender.appendProjectionRecord(
                execution.threadId(),
                toolExecutionRolloutDraft(execution, toolTransitionEventId(execution))
        );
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
        arguments.add(replacement.taskAttempt());
        arguments.add(taskId.toString());
        expected.stream().sorted(Comparator.comparing(Enum::name))
                .map(Enum::name)
                .forEach(arguments::add);

        return Boolean.TRUE.equals(transactionTemplate.execute(status -> {
            int updated = jdbcTemplate.update(
                    """
                    UPDATE agent_tool_execution
                    SET step_id = ?, call_index = ?, tool_name = ?, arguments_json = ?,
                        arguments_hash = ?, snapshot_fingerprint = ?, workspace_revision = ?,
                        retry_mode = ?, status = ?, attempt = ?, success = ?, output = ?,
                        error_code = ?, error_message = ?, failure_kind = ?, updated_at = ?
                    WHERE id = ? AND task_id = ? AND call_id = ? AND task_attempt = ?
                      AND task_attempt = (SELECT attempt FROM agent_task WHERE id = ?)
                      AND status IN (
                    """ + placeholders(expected.size()) + ")",
                    arguments.toArray()
            );
            if (updated != 1) {
                return false;
            }
            rolloutAppender.appendProjectionRecord(
                    replacement.threadId(),
                    toolExecutionRolloutDraft(replacement, toolTransitionEventId(replacement))
            );
            return true;
        }));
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
                updateToolExecutionInternal(changed);
            }
            return new ToolAbortSummary(abortedBeforeDispatch, unknownAfterDispatch);
        }), "close open tool executions for abort");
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
            TurnInputKind inputKind,
            String content,
            boolean triggerTurn,
            Instant now
    ) {
        Objects.requireNonNull(inputKind, "inputKind 不能为空");
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(targetTaskId).orElse(null);
            if (task == null
                    || !task.threadId().equals(threadId)
                    || !task.turnId().equals(targetTurnId)
                    || task.status().isTerminal()
                    || task.status() == TaskStatus.INTERRUPTING) {
                return Optional.<QueuedInput>empty();
            }
            // 与成功响应收口共享 Thread 行锁，使“接收 Steer”与“释放 Active Turn”
            // 在数据库层形成确定顺序，而不是依赖事务隔离级别下的非锁定 COUNT 查询。
            lockThread(threadId);
            Optional<QueuedInput> duplicate = first(jdbcTemplate.query(
                    inputSelect() + " WHERE public_id = ? FOR UPDATE",
                    INPUT_MAPPER,
                    publicId.toString()
            ));
            if (duplicate.isPresent()) {
                QueuedInput existing = duplicate.orElseThrow();
                if (!existing.threadId().equals(threadId)
                        || !existing.targetTurnId().equals(targetTurnId)
                        || !existing.targetTaskId().equals(targetTaskId)
                        || existing.inputKind() != inputKind
                        || !existing.content().equals(content)
                        || existing.triggerTurn() != triggerTurn) {
                    throw new IllegalStateException("输入 publicId 已绑定到其他事实");
                }
                return Optional.of(existing);
            }
            long sequence = insertInput(
                    publicId, threadId, targetTurnId, task.id(), task.attempt(), content,
                    inputKind, triggerTurn, now
            );
            return Optional.of(new QueuedInput(
                    sequence, publicId, threadId, targetTurnId, task.id(), task.attempt(),
                    inputKind, content, triggerTurn, InputStatus.PENDING, null, null, now
            ));
        }), "enqueue active task input");
    }
    /**
     * 原子认领 Steer、写入 Transcript/Item 并确认 APPLIED。
     */
    @Override
    public List<QueuedInput> applyPendingInputs(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            int expectedTaskAttempt,
            Instant now
    ) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(taskId).orElse(null);
            if (!matchesAttempt(task, threadId, turnId, null, expectedTaskAttempt)) {
                return List.<QueuedInput>of();
            }
            List<QueuedInput> pending = jdbcTemplate.query(
                    inputSelect() + """
                     WHERE thread_id = ? AND target_turn_id = ? AND target_task_id = ?
                       AND processing_status = 'PENDING'
                     ORDER BY sequence_no
                     FOR UPDATE
                    """,
                    INPUT_MAPPER,
                    threadId.toString(), turnId.toString(), taskId.toString()
            );
            List<QueuedInput> applied = new ArrayList<>(pending.size());
            for (QueuedInput input : pending) {
                int claimed = jdbcTemplate.update(
                        """
                        UPDATE agent_input_queue
                        SET processing_status = 'CLAIMED', task_attempt = ?, claimed_at = ?
                        WHERE sequence_no = ? AND processing_status = 'PENDING'
                        """,
                        expectedTaskAttempt, timestamp(now), input.sequence()
                );
                if (claimed != 1) {
                    throw new IllegalStateException("Failed to claim steer input: " + input.publicId());
                }
                insertTranscript(task, null, expectedTaskAttempt, new TranscriptWrite(
                        input.publicId(),
                        input.inputKind() == TurnInputKind.USER
                                ? TranscriptEntryType.USER
                                : TranscriptEntryType.INTERNAL_CONTEXT,
                        null, null, null,
                        input.content(), now
                ));
                insertItem(task, null, expectedTaskAttempt, new ItemWrite(
                        UUID.randomUUID(),
                        input.inputKind() == TurnInputKind.USER
                                ? AgentItemType.STEER_MESSAGE
                                : AgentItemType.INTERNAL_CONTEXT_ADDED,
                        "{\"inputId\":\"" + input.publicId() + "\"}", now
                ));
                requireSingleRow(jdbcTemplate.update(
                        """
                        UPDATE agent_input_queue
                        SET processing_status = 'APPLIED', applied_at = ?
                        WHERE sequence_no = ? AND processing_status = 'CLAIMED'
                          AND task_attempt = ?
                        """,
                        timestamp(now), input.sequence(), expectedTaskAttempt
                ), "steer input", input.publicId());
                applied.add(new QueuedInput(
                        input.sequence(), input.publicId(), input.threadId(), input.targetTurnId(),
                        input.targetTaskId(), expectedTaskAttempt, input.inputKind(), input.content(),
                        input.triggerTurn(), InputStatus.APPLIED, now, now, input.createdAt()
                ));
            }
            return List.copyOf(applied);
        }), "apply pending inputs");
    }
    /**
     * 判断当前对象是否满足指定条件。
     */
    @Override
    public boolean hasPendingInput(UUID threadId, UUID turnId) {
        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM agent_input_queue
                WHERE thread_id = ? AND target_turn_id = ?
                  AND processing_status IN ('PENDING', 'CLAIMED')
                """,
                Integer.class,
                threadId.toString(),
                turnId.toString()
        );
        return count != null && count > 0;
    }
    /**
     * 锁定任务并校验 attempt 后追加生命周期 Item。
     */
    @Override
    public Optional<AgentItem> appendItem(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            int expectedTaskAttempt,
            AgentItemType type,
            String payload,
            Instant now
    ) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(taskId).orElse(null);
            if (!matchesAttempt(task, threadId, turnId, stepId, expectedTaskAttempt)) {
                return Optional.<AgentItem>empty();
            }
            return Optional.of(insertItem(
                    task, stepId, expectedTaskAttempt,
                    new ItemWrite(publicId, type, payload, now)
            ));
        }), "append fenced item");
    }

    /**
     * 在 Thread 行锁内收口 Task、Turn、Thread 和终态历史。
     */
    @Override
    public TaskFinalizationOutcome finalizeTask(TaskFinalization finalization) {
        return requiredTransactionResult(transactionTemplate.execute(transactionStatus -> {
            AgentTask task = lockTask(finalization.taskId()).orElse(null);
            if (task == null
                    || task.attempt() != finalization.expectedTaskAttempt()
                    || !finalization.expectedTaskStatuses().contains(task.status())) {
                return TaskFinalizationOutcome.LOST_RACE;
            }
            lockThread(task.threadId());
            if (finalization.requireNoPendingInput()) {
                Integer count = jdbcTemplate.queryForObject(
                        """
                        SELECT COUNT(*) FROM agent_input_queue
                        WHERE target_task_id = ? AND processing_status IN ('PENDING', 'CLAIMED')
                        """,
                        Integer.class,
                        task.id().toString()
                );
                if (count != null && count > 0) {
                    return TaskFinalizationOutcome.INPUT_PENDING;
                }
            }
            if (finalization.terminalTranscript() != null) {
                insertTranscript(
                        task, null, finalization.expectedTaskAttempt(),
                        finalization.terminalTranscript()
                );
            }

            List<Object> arguments = new ArrayList<>();
            arguments.add(finalization.taskStatus().name());
            arguments.add(timestamp(finalization.finalizedAt()));
            arguments.add(task.id().toString());
            arguments.add(finalization.expectedTaskAttempt());
            finalization.expectedTaskStatuses().stream()
                    .sorted(Comparator.comparing(Enum::name))
                    .map(Enum::name)
                    .forEach(arguments::add);
            int taskUpdated = jdbcTemplate.update(
                    "UPDATE agent_task SET status = ?, updated_at = ? WHERE id = ? AND attempt = ? "
                            + "AND status IN ("
                            + placeholders(finalization.expectedTaskStatuses().size()) + ")",
                    arguments.toArray()
            );
            if (taskUpdated != 1) {
                return TaskFinalizationOutcome.LOST_RACE;
            }
            requireSingleRow(jdbcTemplate.update(
                    "UPDATE agent_turn SET status = ?, updated_at = ? WHERE id = ?",
                    finalization.turnStatus().name(),
                    timestamp(finalization.finalizedAt()),
                    task.turnId().toString()
            ), "turn", task.turnId());
            requireSingleRow(jdbcTemplate.update(
                    """
                    UPDATE agent_thread
                    SET status = ?, active_task_id = NULL,
                        version = version + 1, updated_at = ?
                    WHERE id = ? AND active_task_id = ?
                    """,
                    finalization.threadStatus().name(),
                    timestamp(finalization.finalizedAt()),
                    task.threadId().toString(),
                    task.id().toString()
            ), "thread", task.threadId());
            insertItem(
                    task, null, finalization.expectedTaskAttempt(), finalization.terminalItem()
            );
            return TaskFinalizationOutcome.FINALIZED;
        }), "finalize task aggregate");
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
     * 按排他游标读取有界客户端安全事件页。
     */
    @Override
    public List<AgentItem> listItemsAfter(UUID threadId, long afterExclusive, int limit) {
        if (afterExclusive < 0 || limit < 1 || limit > 1_000) {
            throw new IllegalArgumentException("Invalid item cursor or limit");
        }
        return jdbcTemplate.query(
                """
                SELECT sequence_no, public_id, thread_id, turn_id, task_id, step_id,
                       item_type, payload, created_at
                FROM agent_item
                WHERE thread_id = ? AND sequence_no > ?
                ORDER BY sequence_no
                LIMIT ?
                """,
                ITEM_MAPPER,
                threadId.toString(),
                afterExclusive,
                limit
        );
    }

    /** 在数据库中截取最近 Item，并恢复为 sequence 升序。 */
    @Override
    public List<AgentItem> listRecentItems(UUID threadId, int limit) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        if (limit < 1 || limit > 2_000) {
            throw new IllegalArgumentException("limit 必须位于 1 到 2000");
        }
        return jdbcTemplate.query(
                """
                SELECT sequence_no, public_id, thread_id, turn_id, task_id, step_id,
                       item_type, payload, created_at
                FROM (
                    SELECT sequence_no, public_id, thread_id, turn_id, task_id, step_id,
                           item_type, payload, created_at
                    FROM agent_item
                    WHERE thread_id = ?
                    ORDER BY sequence_no DESC
                    LIMIT ?
                ) recent_item
                ORDER BY sequence_no ASC
                """,
                ITEM_MAPPER,
                threadId.toString(),
                limit
        );
    }

    /**
     * 返回 Thread 当前最大客户端事件 sequence。
     */
    @Override
    public long latestItemSequence(UUID threadId) {
        Long sequence = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(sequence_no), 0) FROM agent_item WHERE thread_id = ?",
                Long.class,
                threadId.toString()
        );
        return sequence == null ? 0 : sequence;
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
     * 校验任务聚合和可选 Step 是否属于调用者持有的 attempt。
     */
    private boolean matchesAttempt(
            AgentTask task,
            UUID threadId,
            UUID turnId,
            UUID stepId,
            int expectedTaskAttempt
    ) {
        if (task == null || task.attempt() != expectedTaskAttempt
                || !task.threadId().equals(threadId) || !task.turnId().equals(turnId)) {
            return false;
        }
        if (stepId == null) {
            return true;
        }
        return !jdbcTemplate.query(
                "SELECT id FROM agent_step WHERE id = ? AND task_id = ? AND task_attempt = ?",
                (rs, rowNum) -> rs.getString("id"),
                stepId.toString(), task.id().toString(), expectedTaskAttempt
        ).isEmpty();
    }

    /**
     * 在当前事务中追加一条带 task attempt 的 Transcript。
     */
    private TranscriptEntry insertTranscript(
            AgentTask task,
            UUID stepId,
            int taskAttempt,
            TranscriptWrite write
    ) {
        Long rolloutSequence = rolloutAppender.appendProjectionRecord(
                task.threadId(),
                new RolloutRecordDraft(
                        write.publicId(),
                        task.turnId(),
                        task.id(),
                        stepId,
                        null,
                        taskAttempt,
                        RolloutRecordType.RESPONSE_ITEM,
                        1,
                        StableRolloutPayload.of(
                                "transcript." + write.type().name().toLowerCase(java.util.Locale.ROOT),
                                1,
                                transcriptRolloutContent(write)
                        ),
                        write.createdAt()
                )
        );
        long historyRevision = currentHistoryRevision(task.threadId());
        long sequence = insertWithGeneratedKey(
                """
                INSERT INTO agent_transcript(
                    public_id, thread_id, turn_id, task_id, task_attempt, step_id, entry_type,
                    call_id, tool_name, success, provider_id, provider_protocol,
                    provider_state_type, provider_state_replayable, content, created_at,
                    rollout_sequence, history_revision, history_visible
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, TRUE)
                """,
                statement -> {
                    statement.setString(1, write.publicId().toString());
                    statement.setString(2, task.threadId().toString());
                    statement.setString(3, task.turnId().toString());
                    statement.setString(4, task.id().toString());
                    statement.setInt(5, taskAttempt);
                    setNullableUuid(statement, 6, stepId);
                    statement.setString(7, write.type().name());
                    setNullableString(statement, 8, write.callId());
                    setNullableString(statement, 9, write.toolName());
                    setNullableBoolean(statement, 10, write.success());
                    ProviderStateRef providerState = write.providerState();
                    setNullableString(statement, 11,
                            providerState == null ? null : providerState.providerId());
                    setNullableString(statement, 12,
                            providerState == null ? null : providerState.providerProtocol());
                    setNullableString(statement, 13,
                            providerState == null ? null : providerState.stateType());
                    setNullableBoolean(statement, 14,
                            providerState == null ? null : providerState.replayable());
                    statement.setString(15, write.content());
                    statement.setTimestamp(16, timestamp(write.createdAt()));
                    if (rolloutSequence == null) {
                        statement.setNull(17, Types.BIGINT);
                    } else {
                        statement.setLong(17, rolloutSequence);
                    }
                    statement.setLong(18, historyRevision);
                }
        );
        return new TranscriptEntry(
                sequence, write.publicId(), task.threadId(), task.turnId(), task.id(), stepId,
                write.type(), write.callId(), write.toolName(), write.success(),
                write.providerState(), write.content(),
                write.createdAt()
        );
    }

    /**
     * 校验工具观察批次只包含唯一且有序的 Tool Result。
     *
     * @param batch 待提交批次
     * @param current 数据库锁定的当前 Step
     */
    private static void validateToolObservationBatch(
            ToolObservationBatch batch,
            AgentStep current
    ) {
        AgentStep completedStep = batch.completedStep();
        if (completedStep.status() != StepStatus.COMPLETED
                || current.sequence() != completedStep.sequence()) {
            throw new IllegalArgumentException("Invalid completed Step in tool observation batch");
        }
        Set<String> callIds = new java.util.HashSet<>();
        for (TranscriptWrite observation : batch.observations()) {
            if (observation.type() != TranscriptEntryType.TOOL_RESULT
                    || observation.callId() == null
                    || !callIds.add(observation.callId())) {
                throw new IllegalArgumentException(
                        "Tool observation batch requires unique TOOL_RESULT call IDs"
                );
            }
        }
    }

    /**
     * 判断已提交的工具结果是否与重放批次完全一致。
     *
     * @param expected 重放批次
     * @param actual 已持久化结果
     * @return 顺序、Call、工具、成功标记和正文均一致时返回 {@code true}
     */
    private static boolean observationsMatch(
            List<TranscriptWrite> expected,
            List<TranscriptEntry> actual
    ) {
        if (expected.size() != actual.size()) {
            return false;
        }
        for (int index = 0; index < expected.size(); index++) {
            TranscriptWrite write = expected.get(index);
            TranscriptEntry entry = actual.get(index);
            if (!Objects.equals(write.callId(), entry.callId())
                    || !Objects.equals(write.toolName(), entry.toolName())
                    || !Objects.equals(write.success(), entry.success())
                    || !Objects.equals(write.content(), entry.content())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 在当前事务中追加一条带 task attempt 的生命周期 Item。
     */
    private AgentItem insertItem(
            AgentTask task,
            UUID stepId,
            int taskAttempt,
            ItemWrite write
    ) {
        Long rolloutSequence = rolloutAppender.appendProjectionRecord(
                task.threadId(),
                new RolloutRecordDraft(
                        write.publicId(),
                        task.turnId(),
                        task.id(),
                        stepId,
                        null,
                        taskAttempt,
                        RolloutRecordType.EVENT_MESSAGE,
                        1,
                        StableRolloutPayload.of(
                                "agent.item." + write.type().name().toLowerCase(java.util.Locale.ROOT),
                                1,
                                write.payload()
                        ),
                        write.createdAt()
                )
        );
        long sequence = insertWithGeneratedKey(
                """
                INSERT INTO agent_item(
                    public_id, thread_id, turn_id, task_id, task_attempt, step_id,
                    item_type, payload, created_at, rollout_sequence
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                statement -> {
                    statement.setString(1, write.publicId().toString());
                    statement.setString(2, task.threadId().toString());
                    statement.setString(3, task.turnId().toString());
                    statement.setString(4, task.id().toString());
                    statement.setInt(5, taskAttempt);
                    setNullableUuid(statement, 6, stepId);
                    statement.setString(7, write.type().name());
                    statement.setString(8, write.payload());
                    statement.setTimestamp(9, timestamp(write.createdAt()));
                    if (rolloutSequence == null) {
                        statement.setNull(10, Types.BIGINT);
                    } else {
                        statement.setLong(10, rolloutSequence);
                    }
                }
        );
        // Outbox 只引用已经脱敏的 Agent Item。它与 Item 和领域状态共用当前事务，
        // 因而事务提交后允许重复投递但不会漏掉持久化终态。
        jdbcTemplate.update(
                """
                INSERT INTO agent_event_outbox(
                    event_id, thread_id, item_sequence, delivery_status, delivery_attempt,
                    available_at, created_at
                ) VALUES (?, ?, ?, 'PENDING', 0, ?, ?)
                """,
                write.publicId().toString(),
                task.threadId().toString(),
                sequence,
                timestamp(write.createdAt()),
                timestamp(write.createdAt())
        );
        return new AgentItem(
                sequence, write.publicId(), task.threadId(), task.turnId(), task.id(), stepId,
                write.type(), write.payload(), write.createdAt()
        );
    }

    /**
     * 写入一条待处理输入并返回数据库生成的全局顺序号。
     */
    private long insertInput(
            UUID publicId,
            UUID threadId,
            UUID targetTurnId,
            UUID targetTaskId,
            int taskAttempt,
            String content,
            TurnInputKind inputKind,
            boolean triggerTurn,
            Instant now
    ) {
        return insertWithGeneratedKey(
                """
                INSERT INTO agent_input_queue(
                    public_id, thread_id, target_turn_id, target_task_id, task_attempt,
                    input_kind, content, trigger_turn, processing_status, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)
                """,
                statement -> {
                    statement.setString(1, publicId.toString());
                    statement.setString(2, threadId.toString());
                    statement.setString(3, targetTurnId.toString());
                    statement.setString(4, targetTaskId.toString());
                    statement.setInt(5, taskAttempt);
                    statement.setString(6, inputKind.name());
                    statement.setString(7, content);
                    statement.setBoolean(8, triggerTurn);
                    statement.setTimestamp(9, timestamp(now));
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
                execution.taskAttempt(),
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
                execution.taskAttempt(),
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
     * 返回读取任务完整持久化字段的基础查询语句。
     */
    private static String taskSelect() {
        return """
                SELECT id, thread_id, turn_id, task_kind, status, provider_id, model_id,
                       model_protocol, model_base_instructions,
                       model_function_tools, model_parallel_tool_calls,
                       model_strict_tool_schema, model_reasoning_state_replay,
                       model_protocol_profile_fingerprint, model_provider_route_fingerprint,
                       max_steps, max_output_tokens, parallel_tool_calls,
                       configuration_fingerprint,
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
                       entry_type, call_id, tool_name, success, provider_id, provider_protocol,
                       provider_state_type, provider_state_replayable, content, created_at
                FROM agent_transcript
                """;
    }

    /**
     * 返回读取工具执行账本完整持久化字段的基础查询语句。
     */
    private static String toolExecutionSelect() {
        return """
                SELECT id, thread_id, turn_id, task_id, task_attempt, step_id, call_index,
                       call_id, tool_name, arguments_json,
                       arguments_hash, snapshot_fingerprint, workspace_revision,
                       retry_mode, status, attempt, success, output, error_code,
                       error_message, failure_kind, created_at, updated_at
                FROM agent_tool_execution
                """;
    }

    /** 返回读取 durable inbox 全部处理字段的基础查询。 */
    private static String inputSelect() {
        return """
                SELECT sequence_no, public_id, thread_id, target_turn_id, target_task_id,
                       task_attempt, input_kind, content, trigger_turn, processing_status,
                       claimed_at, applied_at, created_at
                FROM agent_input_queue
                """;
    }

    /**
     * 按启动状态条件写的占位符顺序构造 JDBC 参数。
     */
    private static Object[] startTaskArguments(
            Instant now,
            UUID taskId,
            int expectedTaskAttempt,
            Set<TaskStatus> expectedStatuses
    ) {
        List<Object> arguments = new ArrayList<>();
        arguments.add(timestamp(now));
        arguments.add(taskId.toString());
        arguments.add(expectedTaskAttempt);
        expectedStatuses.stream().sorted(Comparator.comparing(Enum::name))
                .map(Enum::name)
                .forEach(arguments::add);
        return arguments.toArray();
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
     * 读取当前模型可见历史修订；调用方已经由 Rollout appender 锁定 Thread。
     */
    private long currentHistoryRevision(UUID threadId) {
        Long revision = jdbcTemplate.queryForObject(
                "SELECT history_revision FROM agent_thread WHERE id = ?",
                Long.class,
                threadId.toString()
        );
        if (revision == null) {
            throw new IllegalArgumentException("Unknown thread: " + threadId);
        }
        return revision;
    }

    /**
     * 把 Transcript 结构字段编码成可确定重放且不会发生分隔符歧义的稳定正文。
     */
    private static String transcriptRolloutContent(TranscriptWrite write) {
        ProviderStateRef providerState = write.providerState();
        return stableFields(
                write.type().name(),
                write.callId(),
                write.toolName(),
                write.success() == null ? null : write.success().toString(),
                providerState == null ? null : providerState.providerId(),
                providerState == null ? null : providerState.providerProtocol(),
                providerState == null ? null : providerState.stateType(),
                providerState == null ? null : Boolean.toString(providerState.replayable()),
                write.content()
        );
    }

    /**
     * 创建不包含工具参数和原始输出的工具账本 Rollout 草稿。
     */
    private static RolloutRecordDraft toolExecutionRolloutDraft(
            ToolExecutionRecord execution,
            UUID eventId
    ) {
        return new RolloutRecordDraft(
                eventId,
                execution.turnId(),
                execution.taskId(),
                execution.stepId(),
                execution.id(),
                execution.taskAttempt(),
                RolloutRecordType.EVENT_MESSAGE,
                1,
                StableRolloutPayload.of(
                        "tool.execution." + execution.status().name().toLowerCase(
                                java.util.Locale.ROOT
                        ),
                        1,
                        stableFields(
                                execution.callId(),
                                execution.toolName(),
                                Integer.toString(execution.callIndex()),
                                Integer.toString(execution.attempt()),
                                execution.status().name(),
                                execution.errorCode(),
                                execution.failureKind()
                        )
                ),
                execution.updatedAt()
        );
    }

    /**
     * 从工具执行标识、状态和 attempt 生成跨重试稳定的转换事件标识。
     */
    private static UUID toolTransitionEventId(ToolExecutionRecord execution) {
        String identity = execution.id() + ":" + execution.status() + ":" + execution.attempt();
        return UUID.nameUUIDFromBytes(
                identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)
        );
    }

    /**
     * 使用“字段长度无关”的 Base64 行编码形成稳定载荷。
     *
     * @param values 可空字段列表
     * @return 每个字段独占一行的稳定正文
     */
    private static String stableFields(String... values) {
        StringBuilder encoded = new StringBuilder();
        for (String value : values) {
            if (value == null) {
                encoded.append("-");
            } else {
                encoded.append(Base64.getEncoder().encodeToString(
                        value.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                ));
            }
            encoded.append('\n');
        }
        return encoded.toString();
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
     * 从 Transcript 行恢复供应商状态归属；普通消息返回 {@code null}。
     */
    private static ProviderStateRef providerState(ResultSet resultSet) throws SQLException {
        String providerId = resultSet.getString("provider_id");
        if (providerId == null) {
            return null;
        }
        return new ProviderStateRef(
                providerId,
                resultSet.getString("provider_protocol"),
                resultSet.getString("provider_state_type"),
                resultSet.getBoolean("provider_state_replayable")
        );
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
