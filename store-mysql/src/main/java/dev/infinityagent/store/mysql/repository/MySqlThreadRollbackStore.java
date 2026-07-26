package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.rollout.history.ThreadRollbackCommand;
import dev.infinityagent.rollout.history.ThreadRollbackException;
import dev.infinityagent.rollout.history.ThreadRollbackFailure;
import dev.infinityagent.rollout.history.ThreadRollbackResult;
import dev.infinityagent.rollout.history.ThreadRollbackStore;
import dev.infinityagent.rollout.model.RollbackMarkerPayload;
import dev.infinityagent.rollout.model.RolloutAppendBatch;
import dev.infinityagent.rollout.model.RolloutRecord;
import dev.infinityagent.rollout.model.RolloutRecordDraft;
import dev.infinityagent.rollout.model.RolloutRecordType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 使用 MySQL 事务实现按用户轮次计数的 Thread Rollback。
 *
 * <p>Codex 本地实现通过追加 Rollout marker 后重建内存历史。Infinity 需要同时维护 MySQL
 * Transcript 查询投影，因此在同一事务中追加 marker、递增历史修订、隐藏被回滚 Turn，
 * 并写入客户端安全 Agent Item 与 Outbox 唤醒记录。Transcript 可见性、Agent Item 与
 * Outbox 是 <strong>Infinity 工程适配</strong>；canonical Rollout 仍是完整审计事实来源。</p>
 */
public final class MySqlThreadRollbackStore implements ThreadRollbackStore {
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final MySqlRolloutAppender rolloutAppender;

    /** 创建共享 canonical Rollout 追加器的回滚 Store。 */
    public MySqlThreadRollbackStore(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate
    ) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate 不能为空");
        this.transactionTemplate = Objects.requireNonNull(
                transactionTemplate,
                "transactionTemplate 不能为空"
        );
        this.rolloutAppender = new MySqlRolloutAppender(jdbcTemplate);
    }

    /**
     * 原子校验活动 Turn 与 expected head，追加 marker、查询投影和客户端安全事件。
     */
    @Override
    public ThreadRollbackResult rollback(ThreadRollbackCommand command) {
        Objects.requireNonNull(command, "command 不能为空");
        ThreadRollbackResult result = transactionTemplate.execute(status -> rollbackInTransaction(command));
        if (result == null) {
            throw new IllegalStateException("Thread rollback transaction returned null");
        }
        return result;
    }

    /** 在调用方事务内完成行锁、幂等识别及全部查询和通知投影更新。 */
    private ThreadRollbackResult rollbackInTransaction(ThreadRollbackCommand command) {
        // 先锁定 Thread 再执行幂等查询。MySQL REPEATABLE READ 下，这可避免并发重试
        // 在等待首个事务期间建立旧快照，随后错误地看不到已经提交的 marker。
        ThreadHead head = lockThread(command.threadId());
        RolloutRecord previous = findMarkerByEventId(command.eventId());
        if (previous != null) {
            ThreadRollbackResult result = validateIdempotentMarker(command, previous);
            validateClientEventProjection(command, previous);
            return result;
        }

        if (!"EVENT_LOG".equals(head.rolloutMode())) {
            throw new ThreadRollbackException(
                    ThreadRollbackFailure.HISTORY_UNAVAILABLE,
                    "Thread 没有可回放的 canonical Rollout"
            );
        }
        if (head.activeTaskId() != null) {
            // 与 Codex 一样，活动 Turn 期间不能改写模型可见历史。否则正在采样的
            // Step 会同时观察到新旧两个历史修订，无法解释工具和模型结果归属。
            throw new ThreadRollbackException(
                    ThreadRollbackFailure.ACTIVE_TURN,
                    "活动 Turn 期间不能回滚 Thread"
            );
        }
        if (head.rolloutHeadSequence() != command.expectedHeadSequence()) {
            throw new ThreadRollbackException(
                    ThreadRollbackFailure.STALE_HEAD,
                    "Rollout head 已变化，请刷新后重试"
            );
        }

        List<UUID> turns = newestVisibleUserTurns(command.threadId(), command.numTurns());
        if (turns.size() != command.numTurns()) {
            // 回滚数量是调用方可观察契约，不能在历史不足时静默少回滚几个 Turn。
            throw new ThreadRollbackException(
                    ThreadRollbackFailure.HISTORY_UNAVAILABLE,
                    "可见用户轮次不足，无法完成指定数量的回滚"
            );
        }
        RollbackMarkerPayload marker = new RollbackMarkerPayload(
                command.numTurns(),
                head.historyRevision(),
                head.historyRevision() + 1,
                command.reasonCode()
        );
        // Marker 只能通过专用入口追加。该入口在共享 Appender 中拒绝混入普通记录，
        // 外层事务则保证 marker、Transcript 可见性、Item 与 Outbox 同生共死。
        long markerSequence = rolloutAppender.appendRollbackMarker(new RolloutAppendBatch(
                command.threadId(),
                command.expectedHeadSequence(),
                List.of(new RolloutRecordDraft(
                        command.eventId(),
                        null,
                        null,
                        null,
                        null,
                        0,
                        RolloutRecordType.ROLLBACK_MARKER,
                        1,
                        marker,
                        command.createdAt()
                ))
        )).newHeadSequence();

        hideTranscriptTurns(command.threadId(), turns);
        appendClientSafeRollbackEvent(
                command,
                turns.getFirst(),
                markerSequence,
                marker.newHistoryRevision()
        );
        return new ThreadRollbackResult(
                markerSequence,
                marker.newHistoryRevision(),
                command.numTurns()
        );
    }

    /** 查询相同 eventId 已经提交的回滚标记。 */
    private RolloutRecord findMarkerByEventId(UUID eventId) {
        List<RolloutRecord> rows = jdbcTemplate.query(
                MySqlRolloutAppender.rolloutSelect() + " WHERE event_id = ? FOR UPDATE",
                MySqlRolloutAppender::mapRecord,
                eventId.toString()
        );
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 校验请求重试没有复用其他业务事实的 eventId。 */
    private static ThreadRollbackResult validateIdempotentMarker(
            ThreadRollbackCommand command,
            RolloutRecord record
    ) {
        if (!command.threadId().equals(record.threadId())
                || record.recordType() != RolloutRecordType.ROLLBACK_MARKER
                || !(record.payload() instanceof RollbackMarkerPayload marker)
                || marker.numTurns() != command.numTurns()
                || !marker.reasonCode().equals(command.reasonCode())) {
            throw new ThreadRollbackException(
                    ThreadRollbackFailure.STALE_HEAD,
                    "eventId 已绑定到其他 Rollout 事实"
            );
        }
        return new ThreadRollbackResult(
                record.threadSequence(),
                marker.newHistoryRevision(),
                marker.numTurns()
        );
    }

    /**
     * 校验幂等 marker 同时具有事务内生成的 Item 与 Outbox 投影。
     *
     * <p>正常事务不可能只提交其中一部分；缺失投影表示历史数据损坏或绕开本 Store 写入，
     * 此时必须失败关闭，不能向调用方伪装成完整幂等成功。</p>
     */
    private void validateClientEventProjection(
            ThreadRollbackCommand command,
            RolloutRecord marker
    ) {
        List<Long> rolloutSequences = jdbcTemplate.query(
                """
                SELECT item_record.rollout_sequence
                FROM agent_item item_record
                JOIN agent_event_outbox outbox_record
                  ON outbox_record.item_sequence = item_record.sequence_no
                WHERE item_record.public_id = ?
                  AND item_record.thread_id = ?
                  AND item_record.item_type = ?
                  AND outbox_record.event_id = ?
                  AND outbox_record.thread_id = ?
                FOR UPDATE
                """,
                (resultSet, rowNumber) -> resultSet.getLong("rollout_sequence"),
                command.eventId().toString(),
                command.threadId().toString(),
                AgentItemType.HISTORY_ROLLED_BACK.name(),
                command.eventId().toString(),
                command.threadId().toString()
        );
        if (rolloutSequences.size() != 1
                || rolloutSequences.getFirst() != marker.threadSequence()) {
            throw new IllegalStateException(
                    "Rollback marker is missing its client-safe Item or Outbox projection"
            );
        }
    }

    /** 锁定 Thread Rollout head 与 Active Turn 槽位。 */
    private ThreadHead lockThread(UUID threadId) {
        List<ThreadHead> rows = jdbcTemplate.query(
                """
                SELECT rollout_mode, rollout_head_sequence, history_revision, active_task_id
                FROM agent_thread WHERE id = ? FOR UPDATE
                """,
                (resultSet, rowNumber) -> new ThreadHead(
                        resultSet.getString("rollout_mode"),
                        resultSet.getLong("rollout_head_sequence"),
                        resultSet.getLong("history_revision"),
                        resultSet.getString("active_task_id")
                ),
                threadId.toString()
        );
        if (rows.size() != 1) {
            throw new ThreadRollbackException(
                    ThreadRollbackFailure.HISTORY_UNAVAILABLE,
                    "Thread 不存在"
            );
        }
        return rows.getFirst();
    }

    /** 按当前可见 USER Transcript 的倒序识别最新用户轮次。 */
    private List<UUID> newestVisibleUserTurns(UUID threadId, int limit) {
        return jdbcTemplate.query(
                """
                SELECT turn_id
                FROM agent_transcript
                WHERE thread_id = ? AND history_visible = TRUE AND entry_type = 'USER'
                GROUP BY turn_id
                ORDER BY MAX(sequence_no) DESC
                LIMIT ?
                """,
                (resultSet, rowNumber) -> UUID.fromString(resultSet.getString("turn_id")),
                threadId.toString(),
                limit
        );
    }

    /** 只更新模型上下文查询投影，不删除任何 Transcript 或 canonical Rollout。 */
    private void hideTranscriptTurns(UUID threadId, List<UUID> turnIds) {
        if (turnIds.isEmpty()) {
            return;
        }
        String placeholders = String.join(", ", java.util.Collections.nCopies(turnIds.size(), "?"));
        List<Object> arguments = new ArrayList<>(turnIds.size() + 1);
        arguments.add(threadId.toString());
        turnIds.stream().map(UUID::toString).forEach(arguments::add);
        jdbcTemplate.update(
                "UPDATE agent_transcript SET history_visible = FALSE "
                        + "WHERE thread_id = ? AND turn_id IN (" + placeholders + ")",
                arguments.toArray()
        );
    }

    /**
     * 追加不含用户正文的回滚 Item 和 Outbox 记录。
     *
     * <p>Rollback Marker、Transcript 可见性、Agent Item 与 Outbox 共用外层事务。因而客户端
     * 只能观察到全部成功或全部回滚，不会收到已经回滚但 canonical marker 尚未提交的事件。
     * Item 仅携带数量、sequence 和 revision，不复制 Prompt、Transcript 或 reasonCode。</p>
     */
    private void appendClientSafeRollbackEvent(
            ThreadRollbackCommand command,
            UUID eventTurnId,
            long markerSequence,
            long historyRevision
    ) {
        String payload = "{\"numTurns\":" + command.numTurns()
                + ",\"markerSequence\":" + markerSequence
                + ",\"historyRevision\":" + historyRevision + "}";
        int insertedItems = jdbcTemplate.update(
                """
                INSERT INTO agent_item(
                    public_id, thread_id, turn_id, task_id, task_attempt, step_id,
                    item_type, payload, created_at, rollout_sequence
                ) VALUES (?, ?, ?, NULL, NULL, NULL, ?, CAST(? AS JSON), ?, ?)
                """,
                command.eventId().toString(),
                command.threadId().toString(),
                eventTurnId.toString(),
                AgentItemType.HISTORY_ROLLED_BACK.name(),
                payload,
                Timestamp.from(command.createdAt()),
                markerSequence
        );
        requireSingleRow(insertedItems, "rollback Agent Item");

        Long itemSequence = jdbcTemplate.queryForObject(
                "SELECT sequence_no FROM agent_item WHERE public_id = ?",
                Long.class,
                command.eventId().toString()
        );
        if (itemSequence == null) {
            throw new IllegalStateException("Rollback item sequence was not generated");
        }
        int insertedOutboxEvents = jdbcTemplate.update(
                """
                INSERT INTO agent_event_outbox(
                    event_id, thread_id, item_sequence, delivery_status, delivery_attempt,
                    available_at, created_at
                ) VALUES (?, ?, ?, 'PENDING', 0, ?, ?)
                """,
                command.eventId().toString(),
                command.threadId().toString(),
                itemSequence,
                Timestamp.from(command.createdAt()),
                Timestamp.from(command.createdAt())
        );
        requireSingleRow(insertedOutboxEvents, "rollback Outbox event");
    }

    /** 确保事务投影只写入一行，避免静默提交缺失的客户端可见事实。 */
    private static void requireSingleRow(int affectedRows, String operation) {
        if (affectedRows != 1) {
            throw new IllegalStateException(operation + " affected unexpected rows: " + affectedRows);
        }
    }

    /** 保存 Thread 行锁读取到的 Rollout 与活动任务状态。 */
    private record ThreadHead(
            String rolloutMode,
            long rolloutHeadSequence,
            long historyRevision,
            String activeTaskId
    ) {
    }
}
