package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.rollout.model.RollbackMarkerPayload;
import dev.infinityagent.rollout.model.RolloutAppendBatch;
import dev.infinityagent.rollout.model.RolloutAppendResult;
import dev.infinityagent.rollout.model.RolloutPayload;
import dev.infinityagent.rollout.model.RolloutRecord;
import dev.infinityagent.rollout.model.RolloutRecordDraft;
import dev.infinityagent.rollout.model.RolloutRecordType;
import dev.infinityagent.rollout.model.StableRolloutPayload;
import dev.infinityagent.rollout.policy.RolloutPersistencePolicy;
import dev.infinityagent.rollout.store.RolloutConcurrencyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 在调用方已经建立的 MySQL 事务中追加 canonical Rollout。
 *
 * <p>该协作者不创建独立事务，因而可以与 Runtime 投影、Agent Item 和 Outbox 一起提交。
 * 公开 {@link MySqlRolloutStore} 与 {@link MySqlAgentStateStore} 共用此实现，避免两套 sequence
 * 分配逻辑产生不一致。</p>
 */
final class MySqlRolloutAppender {
    private final JdbcTemplate jdbcTemplate;
    private final RolloutPersistencePolicy persistencePolicy;

    /**
     * 创建事务内 Rollout 追加器。
     *
     * @param jdbcTemplate JDBC 模板
     */
    MySqlRolloutAppender(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, RolloutPersistencePolicy.strictVersionOne());
    }

    /**
     * 创建使用显式持久化准入策略的事务内追加器。
     *
     * @param jdbcTemplate JDBC 模板
     * @param persistencePolicy envelope schema、记录类型与载荷预算策略
     */
    MySqlRolloutAppender(
            JdbcTemplate jdbcTemplate,
            RolloutPersistencePolicy persistencePolicy
    ) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.persistencePolicy = Objects.requireNonNull(
                persistencePolicy,
                "persistencePolicy must not be null"
        );
    }

    /**
     * 校验 expected head 并原子追加一个连续批次。
     *
     * @param batch 待追加批次
     * @return 已分配 sequence 的记录
     */
    RolloutAppendResult append(RolloutAppendBatch batch) {
        // 共享 Appender 是所有 MySQL 聚合事务的最后持久化边界。即使上层 Store 已经校验，
        // 这里仍必须再次失败关闭，防止领域投影直接调用追加器时绕开 schema 与载荷预算。
        persistencePolicy.validateOrdinaryAppend(batch);
        return appendValidated(batch);
    }

    /**
     * 仅供 {@link MySqlThreadRollbackStore} 在完整回滚事务中追加单条 marker。
     *
     * <p>该入口与普通 append 分离，避免只写 canonical marker 却漏写 Transcript 可见性、
     * 客户端 Item 或 Outbox。</p>
     */
    RolloutAppendResult appendRollbackMarker(RolloutAppendBatch batch) {
        persistencePolicy.validateRollbackAppend(batch);
        return appendValidated(batch);
    }

    /** 在准入通过后锁定 head、分配 sequence 并插入整个批次。 */
    private RolloutAppendResult appendValidated(RolloutAppendBatch batch) {
        ThreadRolloutHead head = lockHead(batch.threadId());
        if (!"EVENT_LOG".equals(head.mode())) {
            throw new IllegalStateException("Thread does not use canonical Rollout mode");
        }
        if (head.sequence() != batch.expectedHeadSequence()) {
            Optional<RolloutAppendResult> idempotent = findIdempotentBatch(batch);
            if (idempotent.isPresent()) {
                return idempotent.orElseThrow();
            }
            throw concurrency(
                    batch.threadId(),
                    batch.expectedHeadSequence(),
                    head.sequence()
            );
        }
        if (head.sequence() == 0
                && batch.records().getFirst().recordType() != RolloutRecordType.SESSION_META) {
            throw new IllegalArgumentException("Rollout first record must be SESSION_META");
        }

        List<RolloutRecord> assigned = new ArrayList<>(batch.records().size());
        long sequence = head.sequence();
        long historyRevision = head.historyRevision();
        for (RolloutRecordDraft draft : batch.records()) {
            RolloutRecord record = draft.assignSequence(batch.threadId(), ++sequence);
            if (record.payload() instanceof RollbackMarkerPayload marker) {
                if (marker.previousHistoryRevision() != historyRevision) {
                    throw concurrency(
                            batch.threadId(),
                            marker.previousHistoryRevision(),
                            historyRevision
                    );
                }
                historyRevision = marker.newHistoryRevision();
            }
            insert(record);
            assigned.add(record);
        }
        int updated = jdbcTemplate.update(
                """
                UPDATE agent_thread
                SET rollout_head_sequence = ?, history_revision = ?, updated_at = updated_at
                WHERE id = ? AND rollout_head_sequence = ? AND rollout_mode = 'EVENT_LOG'
                """,
                sequence,
                historyRevision,
                batch.threadId().toString(),
                head.sequence()
        );
        if (updated != 1) {
            throw concurrency(
                    batch.threadId(),
                    head.sequence(),
                    currentHead(batch.threadId())
            );
        }
        return new RolloutAppendResult(head.sequence(), sequence, assigned);
    }

    /**
     * 使用当前 head 追加单条内部记录，并返回分配到的 sequence。
     *
     * @param threadId Thread 标识
     * @param draft 单条记录
     * @return canonical Thread sequence；Legacy Thread 返回 {@code null}
     */
    Long appendProjectionRecord(UUID threadId, RolloutRecordDraft draft) {
        ThreadRolloutHead head = lockHead(threadId);
        if (!"EVENT_LOG".equals(head.mode())) {
            return null;
        }
        return append(new RolloutAppendBatch(threadId, head.sequence(), List.of(draft)))
                .newHeadSequence();
    }

    /** 读取并锁定 Thread Rollout head。 */
    private ThreadRolloutHead lockHead(UUID threadId) {
        List<ThreadRolloutHead> rows = jdbcTemplate.query(
                """
                SELECT rollout_mode, rollout_head_sequence, history_revision
                FROM agent_thread WHERE id = ? FOR UPDATE
                """,
                (resultSet, rowNumber) -> new ThreadRolloutHead(
                        resultSet.getString("rollout_mode"),
                        resultSet.getLong("rollout_head_sequence"),
                        resultSet.getLong("history_revision")
                ),
                threadId.toString()
        );
        if (rows.size() != 1) {
            throw new IllegalArgumentException("Unknown thread: " + threadId);
        }
        return rows.getFirst();
    }

    /** 返回 Thread 当前 head，不获取排他锁。 */
    private long currentHead(UUID threadId) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT rollout_head_sequence FROM agent_thread WHERE id = ?",
                Long.class,
                threadId.toString()
        );
        return value == null ? 0 : value;
    }

    /**
     * 在 expected head 已变化时识别完全相同的幂等批次。
     */
    private Optional<RolloutAppendResult> findIdempotentBatch(RolloutAppendBatch batch) {
        List<RolloutRecord> records = new ArrayList<>(batch.records().size());
        for (RolloutRecordDraft draft : batch.records()) {
            List<RolloutRecord> matches = jdbcTemplate.query(
                    rolloutSelect() + " WHERE event_id = ?",
                    MySqlRolloutAppender::mapRecord,
                    draft.eventId().toString()
            );
            if (matches.size() != 1) {
                return Optional.empty();
            }
            RolloutRecord existing = matches.getFirst();
            RolloutRecord expected = draft.assignSequence(
                    batch.threadId(),
                    existing.threadSequence()
            );
            if (!existing.canonicalForm().equals(expected.canonicalForm())) {
                return Optional.empty();
            }
            records.add(existing);
        }
        records.sort(java.util.Comparator.comparingLong(RolloutRecord::threadSequence));
        long first = records.getFirst().threadSequence();
        long last = records.getLast().threadSequence();
        if (first != batch.expectedHeadSequence() + 1
                || last - first + 1 != records.size()) {
            return Optional.empty();
        }
        return Optional.of(new RolloutAppendResult(first - 1, last, records));
    }

    /** 在当前事务中插入一条不可变 Rollout 记录。 */
    private void insert(RolloutRecord record) {
        RolloutPayload payload = record.payload();
        StableRolloutPayload stable = payload instanceof StableRolloutPayload value ? value : null;
        RollbackMarkerPayload rollback = payload instanceof RollbackMarkerPayload value
                ? value : null;
        jdbcTemplate.update(
                """
                INSERT INTO agent_rollout_record(
                    thread_id, thread_sequence, event_id, turn_id, task_id, step_id,
                    tool_execution_id, origin_task_attempt, record_type, schema_version,
                    payload_type, payload_version, payload_content, payload_sha256,
                    rollback_num_turns,
                    rollback_previous_revision, rollback_new_revision, rollback_reason_code,
                    created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                record.threadId().toString(),
                record.threadSequence(),
                record.eventId().toString(),
                nullableUuid(record.turnId()),
                nullableUuid(record.taskId()),
                nullableUuid(record.stepId()),
                nullableUuid(record.toolExecutionId()),
                record.originTaskAttempt(),
                record.recordType().name(),
                record.schemaVersion(),
                payload.payloadType(),
                payload.payloadVersion(),
                stable == null ? null : stable.content(),
                stable == null ? null : stable.contentSha256(),
                rollback == null ? null : rollback.numTurns(),
                rollback == null ? null : rollback.previousHistoryRevision(),
                rollback == null ? null : rollback.newHistoryRevision(),
                rollback == null ? null : rollback.reasonCode(),
                Timestamp.from(record.createdAt())
        );
    }

    /** 返回读取 Rollout envelope 所需的公共 SQL。 */
    static String rolloutSelect() {
        return """
                SELECT thread_id, thread_sequence, event_id, turn_id, task_id, step_id,
                       tool_execution_id, origin_task_attempt, record_type, schema_version,
                       payload_type, payload_version, payload_content, payload_sha256,
                       rollback_num_turns,
                       rollback_previous_revision, rollback_new_revision, rollback_reason_code,
                       created_at
                FROM agent_rollout_record
                """;
    }

    /** 把 Rollout 结果集转换为纯 Java envelope。 */
    static RolloutRecord mapRecord(ResultSet resultSet, int rowNumber) throws SQLException {
        RolloutRecordType type = RolloutRecordType.valueOf(resultSet.getString("record_type"));
        RolloutPayload payload;
        if (type == RolloutRecordType.ROLLBACK_MARKER) {
            payload = new RollbackMarkerPayload(
                    resultSet.getInt("rollback_num_turns"),
                    resultSet.getLong("rollback_previous_revision"),
                    resultSet.getLong("rollback_new_revision"),
                    resultSet.getString("rollback_reason_code")
            );
        } else {
            payload = new StableRolloutPayload(
                    resultSet.getString("payload_type"),
                    resultSet.getInt("payload_version"),
                    resultSet.getString("payload_content"),
                    resultSet.getString("payload_sha256")
            );
        }
        return new RolloutRecord(
                resultSet.getLong("thread_sequence"),
                UUID.fromString(resultSet.getString("event_id")),
                UUID.fromString(resultSet.getString("thread_id")),
                readUuid(resultSet, "turn_id"),
                readUuid(resultSet, "task_id"),
                readUuid(resultSet, "step_id"),
                readUuid(resultSet, "tool_execution_id"),
                resultSet.getInt("origin_task_attempt"),
                type,
                resultSet.getInt("schema_version"),
                payload,
                resultSet.getTimestamp("created_at").toInstant()
        );
    }

    /** 把可空 UUID 转换为 JDBC 字符值。 */
    private static String nullableUuid(UUID value) {
        return value == null ? null : value.toString();
    }

    /** 从可空字符列读取 UUID。 */
    private static UUID readUuid(ResultSet resultSet, String column) throws SQLException {
        String value = resultSet.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    /** 创建不包含业务载荷的稳定 Rollout 并发异常。 */
    private static RolloutConcurrencyException concurrency(
            UUID threadId,
            long expected,
            long actual
    ) {
        return new RolloutConcurrencyException(
                "Rollout head changed: thread=" + threadId
                        + " expected=" + expected + " actual=" + actual
        );
    }

    /** 保存 Thread 的 Rollout 模式、head 与历史修订。 */
    private record ThreadRolloutHead(String mode, long sequence, long historyRevision) {
    }
}
