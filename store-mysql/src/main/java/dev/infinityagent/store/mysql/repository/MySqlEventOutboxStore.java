package dev.infinityagent.store.mysql.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 使用 MySQL {@code FOR UPDATE SKIP LOCKED} 实现至少一次 Outbox 认领与确认。
 */
public final class MySqlEventOutboxStore {
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    /**
     * 创建 MySQL Outbox 存储。
     *
     * @param jdbcTemplate JDBC 模板
     * @param transactionTemplate 事务模板
     */
    public MySqlEventOutboxStore(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate
    ) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.transactionTemplate = Objects.requireNonNull(
                transactionTemplate,
                "transactionTemplate must not be null"
        );
    }

    /**
     * 认领一批可用或认领超时的 Outbox 记录。
     *
     * @param owner 当前分发器标识
     * @param limit 最大认领数
     * @param now 当前时间
     * @param claimTimeout 旧认领失效时长
     * @return 已更新为当前 owner 的投递记录
     */
    public List<OutboxEvent> claim(
            String owner,
            int limit,
            Instant now,
            Duration claimTimeout
    ) {
        requireText(owner, "owner");
        Objects.requireNonNull(now, "now must not be null");
        Objects.requireNonNull(claimTimeout, "claimTimeout must not be null");
        if (limit < 1 || limit > 500 || claimTimeout.isNegative() || claimTimeout.isZero()) {
            throw new IllegalArgumentException("Invalid Outbox claim limit or timeout");
        }
        List<OutboxEvent> claimed = transactionTemplate.execute(status -> {
            List<OutboxRow> rows = jdbcTemplate.query(
                    """
                    SELECT event_id, thread_id, item_sequence, delivery_attempt, available_at
                    FROM agent_event_outbox
                    WHERE available_at <= ?
                      AND (
                        delivery_status = 'PENDING'
                        OR (delivery_status = 'CLAIMED' AND claimed_at < ?)
                      )
                    ORDER BY item_sequence
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                    """,
                    (resultSet, rowNumber) -> new OutboxRow(
                            UUID.fromString(resultSet.getString("event_id")),
                            UUID.fromString(resultSet.getString("thread_id")),
                            resultSet.getLong("item_sequence"),
                            resultSet.getInt("delivery_attempt"),
                            resultSet.getTimestamp("available_at").toInstant()
                    ),
                    Timestamp.from(now),
                    Timestamp.from(now.minus(claimTimeout)),
                    limit
            );
            for (OutboxRow row : rows) {
                jdbcTemplate.update(
                        """
                        UPDATE agent_event_outbox
                        SET delivery_status = 'CLAIMED', claimed_by = ?, claimed_at = ?,
                            delivery_attempt = delivery_attempt + 1
                        WHERE event_id = ?
                        """,
                        owner,
                        Timestamp.from(now),
                        row.eventId().toString()
                );
            }
            return rows.stream()
                    .map(row -> new OutboxEvent(
                            row.eventId(),
                            row.threadId(),
                            row.itemSequence(),
                            row.deliveryAttempt() + 1,
                            row.availableAt()
                    ))
                    .toList();
        });
        return claimed == null ? List.of() : claimed;
    }

    /**
     * 仅由仍持有认领权的 owner 幂等确认投递完成。
     */
    public boolean markPublished(UUID eventId, String owner, Instant now) {
        Objects.requireNonNull(eventId, "eventId must not be null");
        requireText(owner, "owner");
        Objects.requireNonNull(now, "now must not be null");
        return jdbcTemplate.update(
                """
                UPDATE agent_event_outbox
                SET delivery_status = 'PUBLISHED', published_at = ?, claimed_by = NULL,
                    claimed_at = NULL
                WHERE event_id = ? AND delivery_status = 'CLAIMED' AND claimed_by = ?
                """,
                Timestamp.from(now),
                eventId.toString(),
                owner
        ) == 1;
    }

    /**
     * 投递失败时释放认领并设置下一次可重试时间。
     */
    public boolean releaseForRetry(
            UUID eventId,
            String owner,
            Instant availableAt
    ) {
        Objects.requireNonNull(eventId, "eventId must not be null");
        requireText(owner, "owner");
        Objects.requireNonNull(availableAt, "availableAt must not be null");
        return jdbcTemplate.update(
                """
                UPDATE agent_event_outbox
                SET delivery_status = 'PENDING', available_at = ?, claimed_by = NULL,
                    claimed_at = NULL
                WHERE event_id = ? AND delivery_status = 'CLAIMED' AND claimed_by = ?
                """,
                Timestamp.from(availableAt),
                eventId.toString(),
                owner
        ) == 1;
    }

    /** 校验普通标识文本。 */
    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    /** 保存认领查询读取到的原始 Outbox 行。 */
    private record OutboxRow(
            UUID eventId,
            UUID threadId,
            long itemSequence,
            int deliveryAttempt,
            Instant availableAt
    ) {
    }
}
