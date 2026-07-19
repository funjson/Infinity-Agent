package dev.infinityagent.store.mysql;


import dev.infinityagent.store.mysql.repository.MySqlAgentStateStore;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.transcript.ProviderStateRef;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.model.TaskModelSnapshot;
import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.tool.ToolExecutionRecord;
import dev.infinityagent.domain.tool.ToolExecutionStatus;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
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
import dev.infinityagent.runtime.store.TranscriptWrite;
import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.event.EventPayloads;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 MySQL 8.4 对 Runtime Harness 持久化契约的实现。
 *
 * <p>该测试需要 Docker，因此通过环境变量显式启用。它重点覆盖内存验收无法证明的事务语义：
 * Thread 串行化租约、任务终态 CAS、Steer 原子准入以及崩溃恢复工具账本。</p>
 */
@EnabledIfEnvironmentVariable(named = "RUN_MYSQL_TESTS", matches = "true")
class MySqlAgentStateStoreIT {
    private static final String HASH_A = "a".repeat(64);
    private static final String HASH_B = "b".repeat(64);
    private static final String HASH_C = "c".repeat(64);

    /**
     * 验证 V8 不会使用迁移时的当前配置猜测历史任务基础指令，V9 删除重复任务级修订。
     *
     * <p>测试先把真实 MySQL 迁移到 V7 并插入一条旧任务，再执行 V8。旧任务必须同时
     * 得到基础指令占位和不可恢复协议标记，列最终收紧为非空 LONGTEXT。随后执行 V9，
     * 必须保留历史任务但删除不参与执行与恢复的 {@code initial_workspace_revision} 列。</p>
     */
    @Test
    void v8MarksHistoricalTasksWithoutBaseInstructionsUnavailable() {
        try (MySQLContainer mysql = new MySQLContainer("mysql:8.4.10")) {
            mysql.start();
            DriverManagerDataSource dataSource = new DriverManagerDataSource(
                    mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword()
            );
            Flyway.configure().dataSource(dataSource).target("7").load().migrate();

            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            UUID threadId = UUID.randomUUID();
            UUID turnId = UUID.randomUUID();
            UUID taskId = UUID.randomUUID();
            Instant now = Instant.parse("2026-07-18T12:00:00Z");
            Timestamp timestamp = Timestamp.from(now);
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_thread(
                        id, provider_id, model_id, workspace_id, working_directory,
                        status, version, created_at, updated_at
                    ) VALUES (?, 'test-provider', 'test-model', 'fixture', '.',
                              'FAILED', 0, ?, ?)
                    """,
                    threadId.toString(), timestamp, timestamp
            );
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_turn(
                        id, thread_id, sequence_no, status, user_input, created_at, updated_at
                    ) VALUES (?, ?, 1, 'FAILED', 'historical', ?, ?)
                    """,
                    turnId.toString(), threadId.toString(), timestamp, timestamp
            );
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_task(
                        id, thread_id, turn_id, task_kind, status, provider_id, model_id,
                        model_protocol, model_function_tools, model_parallel_tool_calls,
                        model_strict_tool_schema, model_reasoning_state_replay,
                        model_protocol_profile_fingerprint, model_provider_route_fingerprint,
                        max_steps, max_output_tokens, parallel_tool_calls,
                        configuration_fingerprint, initial_workspace_revision,
                        attempt, last_completed_step, created_at, updated_at
                    ) VALUES (?, ?, ?, 'REGULAR', 'FAILED', 'test-provider', 'test-model',
                              'OPENAI_RESPONSES', TRUE, FALSE, FALSE, FALSE,
                              'responses-v1', 'route-v1', 16, 8192, FALSE,
                              ?, 'revision-v1', 1, 0, ?, ?)
                    """,
                    taskId.toString(), threadId.toString(), turnId.toString(), HASH_A,
                    timestamp, timestamp
            );

            Flyway.configure().dataSource(dataSource).target("8").load().migrate();

            assertEquals("LEGACY_UNAVAILABLE", jdbcTemplate.queryForObject(
                    "SELECT model_protocol FROM agent_task WHERE id = ?",
                    String.class,
                    taskId.toString()
            ));
            assertEquals("legacy-unavailable", jdbcTemplate.queryForObject(
                    "SELECT model_base_instructions FROM agent_task WHERE id = ?",
                    String.class,
                    taskId.toString()
            ));
            assertEquals("NO", jdbcTemplate.queryForObject(
                    """
                    SELECT IS_NULLABLE FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = DATABASE()
                      AND TABLE_NAME = 'agent_task'
                      AND COLUMN_NAME = 'model_base_instructions'
                    """,
                    String.class
            ));
            assertEquals("longtext", jdbcTemplate.queryForObject(
                    """
                    SELECT DATA_TYPE FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = DATABASE()
                      AND TABLE_NAME = 'agent_task'
                      AND COLUMN_NAME = 'model_base_instructions'
                    """,
                    String.class
            ));

            Flyway.configure().dataSource(dataSource).target("9").load().migrate();
            assertEquals(1L, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM agent_task WHERE id = ?",
                    Long.class,
                    taskId.toString()
            ));
            assertEquals(0L, jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*) FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = DATABASE()
                      AND TABLE_NAME = 'agent_task'
                      AND COLUMN_NAME = 'initial_workspace_revision'
                    """,
                    Long.class
            ));
        }
    }

    @Test
    void persistsAndCoordinatesRuntimeHarnessState() throws Exception {
        try (MySQLContainer mysql = new MySQLContainer("mysql:8.4.10")) {
            mysql.start();
            DriverManagerDataSource dataSource = new DriverManagerDataSource(
                    mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword()
            );
            Flyway.configure().dataSource(dataSource).load().migrate();

            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            MySqlAgentStateStore store = new MySqlAgentStateStore(
                    jdbcTemplate,
                    new TransactionTemplate(new DataSourceTransactionManager(dataSource))
            );

            Instant now = Instant.parse("2026-07-17T12:00:00Z");
            ModelRef model = new ModelRef("fake", "runtime-harness");
            UUID threadId = UUID.randomUUID();
            UUID turnId = UUID.randomUUID();
            UUID taskId = UUID.randomUUID();
            UUID stepId = UUID.randomUUID();

            WorkspaceRef workspaceRef = new WorkspaceRef("fixture", "module/src");
            store.createThread(threadId, model, workspaceRef, now);
            AgentTask task = AgentTask.regular(
                    taskId,
                    threadId,
                    turnId,
                    modelSnapshot(model),
                    16,
                    8192,
                    true,
                    HASH_A,
                    now
            ).withStatus(TaskStatus.QUEUED, now);
            store.createActiveTask(activeTaskCreation(task, "inspect runtime", now));
            assertEquals(
                    task.modelSnapshot(),
                    store.findTask(taskId).orElseThrow().modelSnapshot()
            );

            assertTrue(store.tryAcquireTaskLease(
                    taskId,
                    1,
                    "scheduler-a",
                    now,
                    now.plusSeconds(30)
            ));
            assertTrue(store.startTaskAttempt(
                    taskId,
                    1,
                    Set.of(TaskStatus.QUEUED),
                    new ItemWrite(
                            UUID.randomUUID(),
                            AgentItemType.TASK_STARTED,
                            "{}",
                            now
                    ),
                    new ItemWrite(
                            UUID.randomUUID(),
                            AgentItemType.TURN_STARTED,
                            "{}",
                            now
                    ),
                    now
            ));

            AgentTask competingTask = AgentTask.regular(
                    UUID.randomUUID(),
                    threadId,
                    UUID.randomUUID(),
                    modelSnapshot(model),
                    16,
                    8192,
                    true,
                    HASH_A,
                    now.plusMillis(1)
            ).withStatus(TaskStatus.QUEUED, now.plusMillis(1));
            ActiveTaskConflictException conflict = assertThrows(
                    ActiveTaskConflictException.class,
                    () -> store.createActiveTask(activeTaskCreation(
                            competingTask,
                            "second",
                            now.plusMillis(1)
                    ))
            );
            assertEquals(threadId, conflict.threadId());
            assertEquals(taskId, conflict.activeTaskId());
            assertFalse(store.tryAcquireTaskLease(
                    taskId,
                    1,
                    "scheduler-b",
                    now.plusMillis(1),
                    now.plusSeconds(31)
            ));

            AgentStep step = new AgentStep(
                    stepId,
                    taskId,
                    1,
                    1,
                    StepStatus.TOOLS_RUNNING,
                    HASH_A,
                    HASH_B,
                    HASH_C,
                    "revision-1",
                    now,
                    now
            );
            WorldStateSnapshot contextSnapshot = WorldStateSnapshot.create(
                    "revision-1",
                    java.util.List.of(
                            WorldStateSectionSnapshot.create(
                                    "project-instructions",
                                    "rules-v1",
                                    "项目规则"
                            ),
                            WorldStateSectionSnapshot.create(
                                    "git-status",
                                    "clean",
                                    "branch=main"
                            )
                    )
            );
            step = new AgentStep(
                    step.id(), step.taskId(), step.sequence(), step.taskAttempt(), step.status(),
                    step.snapshotFingerprint(), step.toolCatalogHash(), contextSnapshot.hash(),
                    step.workspaceRevision(), step.createdAt(), step.updatedAt()
            );
            assertTrue(store.prepareModelStep(
                    threadId,
                    turnId,
                    taskId,
                    1,
                    new ModelStepPreparation(
                            step,
                            contextSnapshot,
                            List.of(
                                    new TranscriptWrite(
                                            UUID.randomUUID(), TranscriptEntryType.CONTEXT,
                                            null, null, null, "runtime context", now
                                    ),
                                    new TranscriptWrite(
                                            UUID.randomUUID(), TranscriptEntryType.USER,
                                            null, null, null, "inspect runtime", now
                                    )
                            ),
                            List.of(new ItemWrite(
                                    UUID.randomUUID(), AgentItemType.STEP_STARTED,
                                    "{\"step\":1}", now
                            )),
                            now
                    )
            ));
            assertEquals(
                    contextSnapshot,
                    store.findWorldStateSnapshot(stepId).orElseThrow()
            );

            ToolExecutionRecord runningTool = new ToolExecutionRecord(
                    UUID.randomUUID(),
                    threadId,
                    turnId,
                    taskId,
                    1,
                    stepId,
                    0,
                    "call-1",
                    "echo",
                    "{\"text\":\"hello\"}",
                    HASH_A,
                    HASH_A,
                    "revision-1",
                    "IDEMPOTENT",
                    ToolExecutionStatus.RUNNING,
                    1,
                    null,
                    null,
                    null,
                    null,
                    null,
                    now,
                    now
            );
            store.insertToolExecution(runningTool);
            ToolExecutionRecord malformedArguments = new ToolExecutionRecord(
                    UUID.randomUUID(),
                    threadId,
                    turnId,
                    taskId,
                    1,
                    stepId,
                    1,
                    "call-invalid",
                    "strict_json",
                    "not-json",
                    HASH_B,
                    HASH_A,
                    "revision-1",
                    "IDEMPOTENT",
                    ToolExecutionStatus.FAILED,
                    1,
                    false,
                    null,
                    "INVALID_ARGUMENTS",
                    "arguments must be a JSON object",
                    "MODEL_VISIBLE",
                    now,
                    now
            );
            store.insertToolExecution(malformedArguments);
            assertEquals(
                    "not-json",
                    store.findToolExecution(taskId, "call-invalid").orElseThrow().argumentsJson()
            );

            assertTrue(store.tryEnqueueInputForActiveTask(
                    UUID.randomUUID(),
                    threadId,
                    turnId,
                    taskId,
                    "steer now",
                    true,
                    now.plusSeconds(1)
            ).isPresent());
            assertEquals(
                    1,
                    store.applyPendingInputs(threadId, turnId, taskId, 1, now.plusSeconds(1)).size()
            );
            assertFalse(store.hasPendingInput(threadId, turnId));

            store.releaseTaskLease(taskId, 1, "scheduler-a", now.plusSeconds(2));
            ItemWrite recoveryStarted = new ItemWrite(
                    UUID.randomUUID(),
                    AgentItemType.RECOVERY_STARTED,
                    "{\"state\":\"CLAIMED\"}",
                    now.plusSeconds(3)
            );
            AgentTask recovering = store.beginTaskRecovery(
                    taskId,
                    1,
                    "scheduler-recovery",
                    now.plusSeconds(3),
                    now.plusSeconds(33),
                    recoveryStarted
            ).orElseThrow();
            assertEquals(TaskStatus.RECOVERING, recovering.status());
            assertEquals(2, recovering.attempt());
            // 这里没有预先调用任何 RUNNING→UNKNOWN 辅助方法；恢复事务自身必须固化
            // 派发后结果未知的事实，并同步推进父聚合与恢复审计事件。
            assertEquals(
                    ToolExecutionStatus.UNKNOWN,
                    store.findToolExecution(taskId, "call-1").orElseThrow().status()
            );
            assertEquals(ThreadStatus.RECOVERING, store.findThread(threadId).orElseThrow().status());
            assertEquals(TurnStatus.RECOVERING, store.findTurn(turnId).orElseThrow().status());
            assertEquals(
                    recoveryStarted.publicId(),
                    store.listItems(threadId).getLast().publicId()
            );
            store.releaseTaskLease(
                    taskId,
                    1,
                    "scheduler-recovery",
                    now.plusSeconds(3)
            );
            assertEquals(
                    "scheduler-recovery",
                    store.findTask(taskId).orElseThrow().leaseOwner()
            );
            assertTrue(store.startTaskAttempt(
                    taskId,
                    recovering.attempt(),
                    Set.of(TaskStatus.RECOVERING),
                    new ItemWrite(
                            UUID.randomUUID(),
                            AgentItemType.TASK_STARTED,
                            "{}",
                            now.plusSeconds(3)
                    ),
                    new ItemWrite(
                            UUID.randomUUID(),
                            AgentItemType.TURN_STARTED,
                            "{}",
                            now.plusSeconds(3)
                    ),
                    now.plusSeconds(3)
            ));
            AgentStep adoptedStep = store.findStep(stepId).orElseThrow();
            assertEquals(2, adoptedStep.taskAttempt());
            ToolExecutionRecord adoptedTool = store.findToolExecution(taskId, "call-1")
                    .orElseThrow();
            assertEquals(2, adoptedTool.taskAttempt());
            assertFalse(store.compareAndSetToolExecution(
                    taskId,
                    "call-1",
                    Set.of(ToolExecutionStatus.UNKNOWN),
                    runningTool
            ));
            ToolExecutionRecord retryTool = copyToolExecution(
                    adoptedTool,
                    ToolExecutionStatus.PLANNED,
                    adoptedTool.attempt() + 1,
                    now.plusSeconds(3)
            );
            assertTrue(store.compareAndSetToolExecution(
                    taskId,
                    "call-1",
                    Set.of(ToolExecutionStatus.UNKNOWN),
                    retryTool
            ));

            assertTrue(store.saveStep(
                    adoptedStep.withStatus(StepStatus.COMPLETED, now.plusSeconds(4)),
                    recovering.attempt()
            ));
            assertEquals(
                    contextSnapshot,
                    store.findLatestCompletedWorldStateSnapshot(taskId).orElseThrow()
            );
            TaskFinalization finalization = new TaskFinalization(
                    taskId,
                    recovering.attempt(),
                    Set.of(TaskStatus.RUNNING),
                    TaskStatus.COMPLETED,
                    TurnStatus.COMPLETED,
                    ThreadStatus.IDLE,
                    null,
                    new ItemWrite(
                            UUID.randomUUID(),
                            AgentItemType.TURN_COMPLETED,
                            "{}",
                            now.plusSeconds(4)
                    ),
                    true,
                    now.plusSeconds(4)
            );
            assertEquals(TaskFinalizationOutcome.FINALIZED, store.finalizeTask(finalization));
            assertEquals(TaskFinalizationOutcome.LOST_RACE, store.finalizeTask(finalization));

            assertEquals(workspaceRef, store.findThread(threadId).orElseThrow().workspaceRef());
            assertEquals(ThreadStatus.IDLE, store.findThread(threadId).orElseThrow().status());
            assertEquals(TurnStatus.COMPLETED, store.findTurn(turnId).orElseThrow().status());
            assertEquals(TaskStatus.COMPLETED, store.findTask(taskId).orElseThrow().status());
            assertTrue(store.findActiveTaskForThread(threadId).isEmpty());
            assertEquals(
                    0,
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM agent_thread WHERE id = ? AND active_task_id IS NOT NULL",
                            Integer.class,
                            threadId.toString()
                    )
            );
            assertEquals(1, store.listSteps(taskId).size());
            assertEquals(
                    List.of(
                            TranscriptEntryType.CONTEXT,
                            TranscriptEntryType.USER,
                            TranscriptEntryType.USER
                    ),
                    store.listTaskTranscript(taskId).stream().map(entry -> entry.type()).toList()
            );
            assertEquals(
                    List.of(
                            AgentItemType.USER_MESSAGE,
                            AgentItemType.TASK_QUEUED,
                            AgentItemType.TASK_STARTED,
                            AgentItemType.TURN_STARTED,
                            AgentItemType.STEP_STARTED,
                            AgentItemType.STEER_MESSAGE,
                            AgentItemType.RECOVERY_STARTED,
                            AgentItemType.TASK_STARTED,
                            AgentItemType.TURN_STARTED,
                            AgentItemType.TURN_COMPLETED
                    ),
                    store.listItems(threadId).stream().map(item -> item.type()).toList()
            );

            verifyConcurrentActiveTaskCreation(
                    store,
                    jdbcTemplate,
                    model,
                    now.plusSeconds(10)
            );
            verifyFinalResponseAndSteerAreAtomicallyOrdered(
                    store,
                    model,
                    now.plusSeconds(20)
            );
            verifyStaleAttemptCannotFinalizeFinalResponse(
                    store,
                    model,
                    now.plusSeconds(30)
            );
            verifyTerminatedModelResponseBatch(
                    store,
                    model,
                    now.plusSeconds(40)
            );
            verifyConcurrentAndRepeatedInterruption(
                    store,
                    model,
                    now.plusSeconds(50)
            );
            verifyStaleAttemptCannotRequestInterruption(
                    store,
                    model,
                    now.plusSeconds(60)
            );
        }
    }

    /**
     * 使用两个数据库线程竞争同一任务中断，验证状态与审计 Item 原子且重复请求幂等。
     */
    private static void verifyConcurrentAndRepeatedInterruption(
            MySqlAgentStateStore store,
            ModelRef model,
            Instant now
    ) throws Exception {
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, model, WorkspaceRef.defaultRef(), now);
        AgentTask task = concurrentTask(threadId, model, now);
        store.createActiveTask(activeTaskCreation(task, "concurrent interruption", now));
        assertTrue(store.startTaskAttempt(
                task.id(), task.attempt(), Set.of(TaskStatus.QUEUED),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TASK_STARTED, "{}", now),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TURN_STARTED, "{}", now),
                now
        ));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService contenders = Executors.newFixedThreadPool(2)) {
            Future<TaskInterruptionOutcome> first = contenders.submit(() -> {
                ready.countDown();
                assertTrue(start.await(2, TimeUnit.SECONDS));
                return store.requestTaskInterruption(interruptionRequest(
                        task, "MYSQL_FIRST", now.plusMillis(100)
                ));
            });
            Future<TaskInterruptionOutcome> second = contenders.submit(() -> {
                ready.countDown();
                assertTrue(start.await(2, TimeUnit.SECONDS));
                return store.requestTaskInterruption(interruptionRequest(
                        task, "MYSQL_SECOND", now.plusMillis(100)
                ));
            });
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            start.countDown();

            assertEquals(
                    Set.of(
                            TaskInterruptionOutcome.REQUESTED,
                            TaskInterruptionOutcome.ALREADY_REQUESTED
                    ),
                    Set.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS))
            );
        } finally {
            start.countDown();
        }

        assertEquals(
                TaskInterruptionOutcome.ALREADY_REQUESTED,
                store.requestTaskInterruption(interruptionRequest(
                        task, "MYSQL_REPEAT", now.plusMillis(200)
                ))
        );
        assertEquals(TaskStatus.INTERRUPTING, store.findTask(task.id()).orElseThrow().status());
        assertEquals(1, store.listItems(threadId).stream()
                .filter(item -> item.type() == AgentItemType.TASK_CANCELLATION_REQUESTED)
                .count());
    }

    /** 验证恢复接管后旧 attempt 不能写入中断状态或取消审计事实。 */
    private static void verifyStaleAttemptCannotRequestInterruption(
            MySqlAgentStateStore store,
            ModelRef model,
            Instant now
    ) {
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, model, WorkspaceRef.defaultRef(), now);
        AgentTask task = concurrentTask(threadId, model, now);
        store.createActiveTask(activeTaskCreation(task, "stale interruption", now));
        assertTrue(store.startTaskAttempt(
                task.id(), task.attempt(), Set.of(TaskStatus.QUEUED),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TASK_STARTED, "{}", now),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TURN_STARTED, "{}", now),
                now
        ));
        store.beginTaskRecovery(
                task.id(), 1, "recovery-interruption", now.plusSeconds(1),
                now.plusSeconds(30),
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.RECOVERY_STARTED, "{}", now.plusSeconds(1)
                )
        ).orElseThrow();

        assertEquals(
                TaskInterruptionOutcome.LOST_RACE,
                store.requestTaskInterruption(interruptionRequest(
                        task, "MYSQL_STALE_ATTEMPT", now.plusSeconds(2)
                ))
        );
        assertEquals(0, store.listItems(threadId).stream()
                .filter(item -> item.type() == AgentItemType.TASK_CANCELLATION_REQUESTED)
                .count());
    }

    /**
     * 验证非正常模型终态把完成输出与 FAILED Step 在一个 MySQL 事务中提交。
     *
     * <p>该契约只保存文本与 Provider State；工具调用不会出现在命令中，因此恢复器
     * 无法把截断参数误认为可派发工具。Runtime 场景测试另行验证停止原因与过滤逻辑。</p>
     */
    private static void verifyTerminatedModelResponseBatch(
            MySqlAgentStateStore store,
            ModelRef model,
            Instant now
    ) {
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, model, WorkspaceRef.defaultRef(), now);
        AgentTask task = concurrentTask(threadId, model, now);
        store.createActiveTask(activeTaskCreation(task, "模型非正常终态", now));
        assertTrue(store.startTaskAttempt(
                task.id(), task.attempt(), Set.of(TaskStatus.QUEUED),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TASK_STARTED, "{}", now),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TURN_STARTED, "{}", now),
                now
        ));

        WorldStateSnapshot snapshot = WorldStateSnapshot.create(
                "revision-1",
                List.of(WorldStateSectionSnapshot.create("git-status", "clean", "clean"))
        );
        AgentStep step = new AgentStep(
                UUID.randomUUID(), task.id(), 1, task.attempt(), StepStatus.MODEL_RUNNING,
                HASH_A, HASH_B, snapshot.hash(), "revision-1", now, now
        );
        assertTrue(store.prepareModelStep(
                task.threadId(), task.turnId(), task.id(), task.attempt(),
                new ModelStepPreparation(step, snapshot, List.of(), List.of(), now)
        ));

        Instant failedAt = now.plusMillis(100);
        ModelResponseFailureFinalization finalization = new ModelResponseFailureFinalization(
                task.id(), task.attempt(), step.id(), StepStatus.MODEL_RUNNING,
                List.of(
                        new TranscriptWrite(
                                UUID.randomUUID(), TranscriptEntryType.ASSISTANT_TEXT,
                                null, null, null, "已完成的部分文本", failedAt
                        ),
                        new TranscriptWrite(
                                UUID.randomUUID(), TranscriptEntryType.PROVIDER_STATE,
                                null, null, null,
                                new ProviderStateRef(
                                        model.providerId(), "FAKE", "completed_state", true
                                ),
                                "{\"state\":\"completed\"}",
                                failedAt
                        )
                ),
                List.of(new ItemWrite(
                        UUID.randomUUID(), AgentItemType.MODEL_TEXT,
                        "{\"text\":\"已完成的部分文本\"}", failedAt
                )),
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.ERROR,
                        "{\"code\":\"MODEL_MAX_OUTPUT_REACHED\","
                                + "\"message\":\"模型输出达到上限，当前响应未完整结束\"}",
                        failedAt
                ),
                failedAt
        );
        assertEquals(
                TaskFinalizationOutcome.FINALIZED,
                store.finalizeModelResponseFailure(finalization)
        );

        assertEquals(StepStatus.FAILED, store.findStep(step.id()).orElseThrow().status());
        assertEquals(TaskStatus.FAILED, store.findTask(task.id()).orElseThrow().status());
        assertEquals(TurnStatus.FAILED, store.findTurn(task.turnId()).orElseThrow().status());
        assertEquals(ThreadStatus.FAILED, store.findThread(threadId).orElseThrow().status());
        assertTrue(store.findActiveTaskForThread(threadId).isEmpty());
        assertTrue(store.findRecoverableTasks(now.plusSeconds(60)).isEmpty());
        assertEquals(
                List.of(
                        TranscriptEntryType.ASSISTANT_TEXT,
                        TranscriptEntryType.PROVIDER_STATE
                ),
                store.listTaskTranscript(task.id()).stream().map(entry -> entry.type()).toList()
        );
        assertTrue(store.listToolExecutions(task.id()).isEmpty());
        assertEquals(
                1,
                store.listItems(threadId).stream()
                        .filter(item -> step.id().equals(item.stepId()))
                        .filter(item -> item.type() == AgentItemType.MODEL_TEXT)
                        .count()
        );
        assertEquals(
                TaskFinalizationOutcome.LOST_RACE,
                store.finalizeModelResponseFailure(finalization)
        );
    }

    /**
     * 使用两个数据库线程竞争最终响应和 Steer，验证只会形成两种完整顺序之一。
     *
     * <p>Steer 先持锁时，最终响应事务完成 Step 后返回 INPUT_PENDING；最终响应先持锁时，
     * Task/Turn/Thread 聚合一次提交完成，随后 Steer 因任务已终结而被拒绝。</p>
     */
    private static void verifyFinalResponseAndSteerAreAtomicallyOrdered(
            MySqlAgentStateStore store,
            ModelRef model,
            Instant now
    ) throws Exception {
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, model, WorkspaceRef.defaultRef(), now);
        AgentTask task = concurrentTask(threadId, model, now);
        store.createActiveTask(activeTaskCreation(task, "final response", now));
        assertTrue(store.startTaskAttempt(
                task.id(), task.attempt(), Set.of(TaskStatus.QUEUED),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TASK_STARTED, "{}", now),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TURN_STARTED, "{}", now),
                now
        ));
        AgentStep finalStep = prepareFinalReadyStep(store, task, 1, now);
        FinalResponseFinalization finalization = finalResponseFinalization(
                task, finalStep, task.attempt(), now.plusSeconds(1)
        );
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService contenders = Executors.newFixedThreadPool(2)) {
            Future<TaskFinalizationOutcome> finalized = contenders.submit(() -> {
                ready.countDown();
                assertTrue(start.await(2, TimeUnit.SECONDS));
                return store.finalizeFinalResponse(finalization);
            });
            Future<Optional<dev.infinityagent.domain.task.QueuedInput>> steered =
                    contenders.submit(() -> {
                        ready.countDown();
                        assertTrue(start.await(2, TimeUnit.SECONDS));
                        return store.tryEnqueueInputForActiveTask(
                                UUID.randomUUID(), threadId, task.turnId(), task.id(),
                                "late steer", true, now.plusMillis(500)
                        );
                    });
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            start.countDown();

            TaskFinalizationOutcome outcome = finalized.get(5, TimeUnit.SECONDS);
            Optional<dev.infinityagent.domain.task.QueuedInput> input =
                    steered.get(5, TimeUnit.SECONDS);
            AgentTask persistedTask = store.findTask(task.id()).orElseThrow();
            assertEquals(
                    StepStatus.COMPLETED,
                    store.findStep(finalStep.id()).orElseThrow().status()
            );
            assertEquals(1, persistedTask.lastCompletedStep());
            if (outcome == TaskFinalizationOutcome.FINALIZED) {
                assertTrue(input.isEmpty());
                assertEquals(TaskStatus.COMPLETED, persistedTask.status());
                assertEquals(
                        TurnStatus.COMPLETED,
                        store.findTurn(task.turnId()).orElseThrow().status()
                );
                assertEquals(ThreadStatus.IDLE, store.findThread(threadId).orElseThrow().status());
            } else {
                assertEquals(TaskFinalizationOutcome.INPUT_PENDING, outcome);
                assertTrue(input.isPresent());
                assertEquals(TaskStatus.RUNNING, persistedTask.status());
                assertEquals(
                        TurnStatus.RUNNING,
                        store.findTurn(task.turnId()).orElseThrow().status()
                );
                assertEquals(
                        ThreadStatus.RUNNING,
                        store.findThread(threadId).orElseThrow().status()
                );
            }
        } finally {
            start.countDown();
        }
    }

    /** 验证恢复接管后旧执行者不能完成 FINAL_READY Step 或推进任务进度。 */
    private static void verifyStaleAttemptCannotFinalizeFinalResponse(
            MySqlAgentStateStore store,
            ModelRef model,
            Instant now
    ) {
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, model, WorkspaceRef.defaultRef(), now);
        AgentTask task = concurrentTask(threadId, model, now);
        store.createActiveTask(activeTaskCreation(task, "stale final response", now));
        assertTrue(store.startTaskAttempt(
                task.id(), task.attempt(), Set.of(TaskStatus.QUEUED),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TASK_STARTED, "{}", now),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TURN_STARTED, "{}", now),
                now
        ));
        AgentStep finalStep = prepareFinalReadyStep(store, task, 1, now);
        store.beginTaskRecovery(
                task.id(), 1, "recovery-final-response", now.plusSeconds(1),
                now.plusSeconds(30),
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.RECOVERY_STARTED, "{}", now.plusSeconds(1)
                )
        ).orElseThrow();

        assertEquals(
                TaskFinalizationOutcome.LOST_RACE,
                store.finalizeFinalResponse(finalResponseFinalization(
                        task, finalStep, 1, now.plusSeconds(2)
                ))
        );
        assertEquals(
                StepStatus.FINAL_READY,
                store.findStep(finalStep.id()).orElseThrow().status()
        );
        assertEquals(0, store.findTask(task.id()).orElseThrow().lastCompletedStep());
    }

    /** 创建并持久化一个已经完整收到最终模型响应的 Step。 */
    private static AgentStep prepareFinalReadyStep(
            MySqlAgentStateStore store,
            AgentTask task,
            int sequence,
            Instant now
    ) {
        WorldStateSnapshot snapshot = WorldStateSnapshot.create(
                "revision-1",
                List.of(WorldStateSectionSnapshot.create("git-status", "clean", "clean"))
        );
        AgentStep step = new AgentStep(
                UUID.randomUUID(), task.id(), sequence, task.attempt(), StepStatus.MODEL_RUNNING,
                HASH_A, HASH_B, snapshot.hash(), "revision-1", now, now
        );
        assertTrue(store.prepareModelStep(
                task.threadId(), task.turnId(), task.id(), task.attempt(),
                new ModelStepPreparation(step, snapshot, List.of(), List.of(), now)
        ));
        assertTrue(store.persistModelOutputBatch(new ModelOutputBatch(
                task.id(), step.id(), task.attempt(), StepStatus.MODEL_RUNNING,
                StepStatus.FINAL_READY, List.of(), List.of(), now.plusMillis(100)
        )));
        return store.findStep(step.id()).orElseThrow();
    }

    /** 创建 FINAL_READY Step 和成功聚合的单事务收口命令。 */
    private static FinalResponseFinalization finalResponseFinalization(
            AgentTask task,
            AgentStep finalStep,
            int expectedAttempt,
            Instant now
    ) {
        return new FinalResponseFinalization(
                task.id(), expectedAttempt, finalStep.id(),
                new ItemWrite(UUID.randomUUID(), AgentItemType.STEP_COMPLETED, "{}", now),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TURN_COMPLETED, "{}", now),
                now
        );
    }

    /**
     * 使用两个数据库线程同时竞争同一 Thread 行，验证只有一个 Active Turn 事务胜出。
     *
     * <p>失败方必须收到 {@link ActiveTaskConflictException}，随后可重读胜出任务并通过
     * 条件写入投递一次 Steer。测试不解析 MySQL 异常文本，也不允许第二个 Turn/Task
     * 留下半成品记录。</p>
     */
    private static void verifyConcurrentActiveTaskCreation(
            MySqlAgentStateStore store,
            JdbcTemplate jdbcTemplate,
            ModelRef model,
            Instant now
    ) throws Exception {
        UUID threadId = UUID.randomUUID();
        store.createThread(threadId, model, WorkspaceRef.defaultRef(), now);
        AgentTask first = concurrentTask(threadId, model, now);
        AgentTask second = concurrentTask(threadId, model, now);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger conflicts = new AtomicInteger();

        try (ExecutorService contenders = Executors.newFixedThreadPool(2)) {
            Future<Optional<AgentTask>> firstResult = contenders.submit(() -> createContender(
                    store, activeTaskCreation(first, "first concurrent input", now),
                    ready, start, conflicts
            ));
            Future<Optional<AgentTask>> secondResult = contenders.submit(() -> createContender(
                    store, activeTaskCreation(second, "second concurrent input", now),
                    ready, start, conflicts
            ));
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            start.countDown();

            List<AgentTask> winners = List.of(firstResult.get(), secondResult.get()).stream()
                    .flatMap(Optional::stream)
                    .toList();
            assertEquals(1, winners.size());
            assertEquals(1, conflicts.get());
            AgentTask winner = winners.getFirst();
            assertEquals(winner.id(), store.findActiveTaskForThread(threadId).orElseThrow().id());

            // 该条件写入等价于 Submission Loop 捕获显式冲突后的唯一一次 Steer 重试。
            assertTrue(store.tryEnqueueInputForActiveTask(
                    UUID.randomUUID(), threadId, winner.turnId(), winner.id(),
                    "concurrent steer", true, now.plusMillis(1)
            ).isPresent());
            assertTrue(store.hasPendingInput(threadId, winner.turnId()));
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM agent_turn WHERE thread_id = ?",
                    Integer.class,
                    threadId.toString()
            ));
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM agent_task WHERE thread_id = ?",
                    Integer.class,
                    threadId.toString()
            ));
            // STEER_MESSAGE 只在安全点把 Pending Input 写入 Transcript 时追加；此处仅验证
            // 竞争补偿成功入队，不能提前伪造“模型已经看见输入”的审计事实。
            assertEquals(
                    List.of(
                            AgentItemType.USER_MESSAGE,
                            AgentItemType.TASK_QUEUED
                    ),
                    store.listItems(threadId).stream().map(item -> item.type()).toList()
            );
        } finally {
            start.countDown();
        }
    }

    /** 创建并发 Active Turn 测试使用的排队任务。 */
    private static AgentTask concurrentTask(UUID threadId, ModelRef model, Instant now) {
        return AgentTask.regular(
                UUID.randomUUID(), threadId, UUID.randomUUID(), modelSnapshot(model),
                4, 1024, false, HASH_A, now
        ).withStatus(TaskStatus.QUEUED, now);
    }

    /**
     * 等待两个竞争者同时开始，并把唯一的活动槽位冲突统计为显式并发裁决。
     */
    private static Optional<AgentTask> createContender(
            MySqlAgentStateStore store,
            ActiveTaskCreation creation,
            CountDownLatch ready,
            CountDownLatch start,
            AtomicInteger conflicts
    ) throws InterruptedException {
        ready.countDown();
        if (!start.await(2, TimeUnit.SECONDS)) {
            throw new IllegalStateException("并发 Active Turn 测试未能同时启动");
        }
        try {
            return Optional.of(store.createActiveTask(creation));
        } catch (ActiveTaskConflictException expected) {
            conflicts.incrementAndGet();
            return Optional.empty();
        }
    }

    /**
     * 创建一条符合 Active Turn 原子分配协议的测试命令。
     *
     * <p>Turn、Task、首条用户历史与排队事件必须由 Store 在同一事务中写入，测试不能绕过
     * 生产路径分别调用 {@code createTurn} 和 {@code insertTask}，否则会人为制造同一 Thread
     * 存在多个非终态任务的非法状态。</p>
     */
    private static ActiveTaskCreation activeTaskCreation(
            AgentTask task,
            String userInput,
            Instant createdAt
    ) {
        return new ActiveTaskCreation(
                task,
                userInput,
                new ItemWrite(
                        UUID.randomUUID(),
                        AgentItemType.USER_MESSAGE,
                        "{}",
                        createdAt
                ),
                new ItemWrite(
                        UUID.randomUUID(),
                        AgentItemType.TASK_QUEUED,
                        "{}",
                        createdAt
                ),
                createdAt
        );
    }

    /** 创建用于 MySQL 往返验证的无凭证模型快照。 */
    private static TaskModelSnapshot modelSnapshot(ModelRef modelRef) {
        return new TaskModelSnapshot(
                modelRef, "FAKE", "  测试基础指令\n第二行  ", true, false, false, false,
                "default-v1", "default-route-v1"
        );
    }

    /** 创建带安全来源和稳定原因的原子中断请求命令。 */
    private static TaskInterruptionRequest interruptionRequest(
            AgentTask task,
            String source,
            Instant now
    ) {
        return new TaskInterruptionRequest(
                task.id(),
                task.attempt(),
                new ItemWrite(
                        UUID.randomUUID(),
                        AgentItemType.TASK_CANCELLATION_REQUESTED,
                        EventPayloads.cancellationRequested(TaskAbortReason.USER_INTERRUPTED, source),
                        now
                )
        );
    }

    /** 基于原账本创建同一工具调用的新状态，用于验证恢复后的 attempt fencing。 */
    private static ToolExecutionRecord copyToolExecution(
            ToolExecutionRecord source,
            ToolExecutionStatus status,
            int toolAttempt,
            Instant now
    ) {
        return new ToolExecutionRecord(
                source.id(), source.threadId(), source.turnId(), source.taskId(),
                source.taskAttempt(), source.stepId(), source.callIndex(), source.callId(),
                source.toolName(), source.argumentsJson(), source.argumentsHash(),
                source.snapshotFingerprint(), source.workspaceRevision(), source.retryMode(),
                status, toolAttempt, null, null, null, null, null, source.createdAt(), now
        );
    }
}
