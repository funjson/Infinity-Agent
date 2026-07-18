package dev.infinityagent.store.mysql;


import dev.infinityagent.store.mysql.repository.MySqlAgentStateStore;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.model.ModelRef;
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
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    @Test
    void persistsAndCoordinatesRuntimeHarnessState() {
        try (MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4.10")) {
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
            store.createTurn(turnId, threadId, "inspect runtime", now);
            AgentTask task = AgentTask.regular(
                    taskId,
                    threadId,
                    turnId,
                    model,
                    16,
                    8192,
                    true,
                    HASH_A,
                    "revision-1",
                    now
            ).withStatus(TaskStatus.QUEUED, now);
            store.insertTask(task);

            assertTrue(store.tryAcquireTaskLease(
                    taskId,
                    "scheduler-a",
                    now,
                    now.plusSeconds(30)
            ));

            UUID secondTurnId = UUID.randomUUID();
            UUID secondTaskId = UUID.randomUUID();
            store.createTurn(secondTurnId, threadId, "second", now.plusMillis(1));
            store.insertTask(AgentTask.regular(
                    secondTaskId,
                    threadId,
                    secondTurnId,
                    model,
                    16,
                    8192,
                    true,
                    HASH_A,
                    "revision-1",
                    now.plusMillis(1)
            ).withStatus(TaskStatus.QUEUED, now.plusMillis(1)));
            assertFalse(store.tryAcquireTaskLease(
                    secondTaskId,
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
            store.insertStep(step);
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
            store.saveWorldStateSnapshot(
                    threadId,
                    turnId,
                    taskId,
                    stepId,
                    contextSnapshot,
                    now
            );
            assertEquals(
                    contextSnapshot,
                    store.findWorldStateSnapshot(stepId).orElseThrow()
            );
            store.appendTranscript(
                    UUID.randomUUID(),
                    threadId,
                    turnId,
                    taskId,
                    stepId,
                    TranscriptEntryType.USER,
                    null,
                    null,
                    null,
                    "inspect runtime",
                    now
            );
            store.appendItem(
                    UUID.randomUUID(),
                    threadId,
                    turnId,
                    taskId,
                    stepId,
                    AgentItemType.STEP_STARTED,
                    "{\"step\":1}",
                    now
            );

            ToolExecutionRecord runningTool = new ToolExecutionRecord(
                    UUID.randomUUID(),
                    threadId,
                    turnId,
                    taskId,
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
            assertEquals(1, store.drainInputs(threadId, turnId).size());
            assertFalse(store.hasPendingInput(threadId, turnId));

            assertEquals(1, store.markRunningToolExecutionsUnknown(taskId, now.plusSeconds(2)).size());
            assertEquals(
                    ToolExecutionStatus.UNKNOWN,
                    store.findToolExecution(taskId, "call-1").orElseThrow().status()
            );

            store.releaseTaskLease(taskId, "scheduler-a", now.plusSeconds(2));
            store.saveTask(store.findTask(taskId).orElseThrow()
                    .withStatus(TaskStatus.RUNNING, now.plusSeconds(2)));
            AgentTask recovering = store.beginTaskRecovery(
                    taskId,
                    1,
                    "scheduler-recovery",
                    now.plusSeconds(3),
                    now.plusSeconds(33)
            ).orElseThrow();
            assertEquals(TaskStatus.RECOVERING, recovering.status());
            assertEquals(2, recovering.attempt());

            assertTrue(store.compareAndSetTaskStatus(
                    taskId,
                    Set.of(TaskStatus.RECOVERING),
                    TaskStatus.COMPLETED,
                    now.plusSeconds(4)
            ));
            assertFalse(store.compareAndSetTaskStatus(
                    taskId,
                    Set.of(TaskStatus.RECOVERING),
                    TaskStatus.FAILED,
                    now.plusSeconds(5)
            ));

            store.saveStep(step.withStatus(StepStatus.COMPLETED, now.plusSeconds(4)));
            assertEquals(
                    contextSnapshot,
                    store.findLatestCompletedWorldStateSnapshot(taskId).orElseThrow()
            );
            store.updateThreadStatus(threadId, ThreadStatus.IDLE, now.plusSeconds(4));
            store.updateTurnStatus(turnId, TurnStatus.COMPLETED, now.plusSeconds(4));

            assertEquals(workspaceRef, store.findThread(threadId).orElseThrow().workspaceRef());
            assertEquals(ThreadStatus.IDLE, store.findThread(threadId).orElseThrow().status());
            assertEquals(TurnStatus.COMPLETED, store.findTurn(turnId).orElseThrow().status());
            assertEquals(TaskStatus.COMPLETED, store.findTask(taskId).orElseThrow().status());
            assertEquals(1, store.listSteps(taskId).size());
            assertEquals(1, store.listTaskTranscript(taskId).size());
            assertEquals(1, store.listItems(threadId).size());
        }
    }
}
