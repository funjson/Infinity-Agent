package dev.infinityagent.store.mysql;

import dev.infinityagent.rollout.model.RollbackMarkerPayload;
import dev.infinityagent.rollout.model.RolloutAppendBatch;
import dev.infinityagent.rollout.model.RolloutPage;
import dev.infinityagent.rollout.model.RolloutPayload;
import dev.infinityagent.rollout.model.RolloutRecordDraft;
import dev.infinityagent.rollout.model.RolloutRecordType;
import dev.infinityagent.rollout.model.StableRolloutPayload;
import dev.infinityagent.store.mysql.repository.MySqlRolloutStore;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 MySQL canonical Rollout 分页快照和普通追加边界。
 */
@EnabledIfEnvironmentVariable(named = "RUN_MYSQL_TESTS", matches = "true")
class MySqlRolloutStoreIT {

    /**
     * 验证页面不会读到 captured head 之后的记录，且普通入口不能只追加回滚标记。
     */
    @Test
    void boundsPageByCapturedHeadAndRejectsRawRollbackMarker() {
        try (MySQLContainer mysql = new MySQLContainer("mysql:8.4.10")) {
            mysql.start();
            DriverManagerDataSource dataSource = new DriverManagerDataSource(
                    mysql.getJdbcUrl(),
                    mysql.getUsername(),
                    mysql.getPassword()
            );
            Flyway.configure().dataSource(dataSource).load().migrate();

            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            MySqlRolloutStore store = new MySqlRolloutStore(
                    jdbcTemplate,
                    new TransactionTemplate(new DataSourceTransactionManager(dataSource))
            );
            UUID threadId = createEventLogThread(jdbcTemplate);
            Instant now = Instant.parse("2026-07-22T00:00:00Z");

            store.append(batch(
                    threadId,
                    0,
                    RolloutRecordType.SESSION_META,
                    StableRolloutPayload.of("session.meta", 1, "session"),
                    now
            ));
            store.append(batch(
                    threadId,
                    1,
                    RolloutRecordType.EVENT_MESSAGE,
                    StableRolloutPayload.of("event.message", 1, "committed-head"),
                    now.plusSeconds(1)
            ));

            // 人工插入 sequence 3 但保持 Thread head 为 2，用于证明分页 SQL 自身具有 captured
            // head 上界，而不是偶然依赖当前追加事务不会产生 head 之前可见的尾记录。
            insertRecordBeyondHead(jdbcTemplate, threadId, now.plusSeconds(2));

            RolloutPage firstPage = store.readAfter(threadId, 0, 1);
            assertEquals(2, firstPage.headSequence());
            assertEquals(1, firstPage.records().size());
            assertTrue(firstPage.hasMore());

            RolloutPage completePage = store.readAfter(threadId, 0, 10);
            assertEquals(List.of(1L, 2L), completePage.records().stream()
                    .map(record -> record.threadSequence())
                    .toList());
            assertFalse(completePage.hasMore());

            RolloutAppendBatch rawRollback = batch(
                    threadId,
                    2,
                    RolloutRecordType.ROLLBACK_MARKER,
                    new RollbackMarkerPayload(1, 0, 1, "USER_REQUEST"),
                    now.plusSeconds(3)
            );
            assertThrows(IllegalArgumentException.class, () -> store.append(rawRollback));
            assertEquals(0L, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM agent_rollout_record WHERE record_type = 'ROLLBACK_MARKER'",
                    Long.class
            ));
        }
    }

    /** 创建启用 canonical Rollout 且 head 为零的 Thread。 */
    private static UUID createEventLogThread(JdbcTemplate jdbcTemplate) {
        UUID threadId = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.parse("2026-07-22T00:00:00Z"));
        jdbcTemplate.update(
                """
                INSERT INTO agent_thread(
                    id, provider_id, model_id, workspace_id, working_directory,
                    status, version, created_at, updated_at, rollout_mode
                ) VALUES (?, 'test-provider', 'test-model', 'fixture', '.',
                          'CREATED', 0, ?, ?, 'EVENT_LOG')
                """,
                threadId.toString(),
                now,
                now
        );
        return threadId;
    }

    /** 创建包含单条会话级事实的追加批次。 */
    private static RolloutAppendBatch batch(
            UUID threadId,
            long expectedHead,
            RolloutRecordType recordType,
            RolloutPayload payload,
            Instant createdAt
    ) {
        return new RolloutAppendBatch(threadId, expectedHead, List.of(new RolloutRecordDraft(
                UUID.randomUUID(),
                null,
                null,
                null,
                null,
                0,
                recordType,
                1,
                payload,
                createdAt
        )));
    }

    /** 插入一条故意超过 Thread head 的记录，模拟分页两次查询之间出现的新尾部。 */
    private static void insertRecordBeyondHead(
            JdbcTemplate jdbcTemplate,
            UUID threadId,
            Instant createdAt
    ) {
        StableRolloutPayload payload = StableRolloutPayload.of(
                "event.message",
                1,
                "after-captured-head"
        );
        jdbcTemplate.update(
                """
                INSERT INTO agent_rollout_record(
                    thread_id, thread_sequence, event_id, turn_id, task_id, step_id,
                    tool_execution_id, origin_task_attempt, record_type, schema_version,
                    payload_type, payload_version, payload_content, payload_sha256,
                    rollback_num_turns, rollback_previous_revision, rollback_new_revision,
                    rollback_reason_code, created_at
                ) VALUES (?, 3, ?, NULL, NULL, NULL, NULL, 0, 'EVENT_MESSAGE', 1,
                          ?, ?, ?, ?, NULL, NULL, NULL, NULL, ?)
                """,
                threadId.toString(),
                UUID.randomUUID().toString(),
                payload.payloadType(),
                payload.payloadVersion(),
                payload.content(),
                payload.contentSha256(),
                Timestamp.from(createdAt)
        );
    }
}
