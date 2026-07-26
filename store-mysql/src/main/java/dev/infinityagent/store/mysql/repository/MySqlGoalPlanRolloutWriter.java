package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.rollout.model.RolloutAppendBatch;
import dev.infinityagent.rollout.model.RolloutRecordDraft;
import dev.infinityagent.rollout.model.RolloutRecordType;
import dev.infinityagent.rollout.model.StableRolloutPayload;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 在 Goal/Plan 投影事务中锁定 canonical head、追加稳定事件并识别幂等重试。
 *
 * <p>该类型不创建事务。调用方必须先开启 Spring 事务；Goal 使用 Thread→Goal，Plan 使用
 * 项目既有的 Task→Thread→Plan 锁序，从而避免 canonical Rollout 与查询投影出现双写窗口。</p>
 */
final class MySqlGoalPlanRolloutWriter {
    private final JdbcTemplate jdbcTemplate;
    private final MySqlRolloutAppender rolloutAppender;

    /** 创建共享 JDBC 连接和 Rollout 追加器的事务内协作者。 */
    MySqlGoalPlanRolloutWriter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate 不能为空");
        this.rolloutAppender = new MySqlRolloutAppender(jdbcTemplate);
    }

    /**
     * 锁定 Thread 并返回 EVENT_LOG 模式下的当前 canonical head。
     *
     * <p>Legacy Thread 不具备可重放的统一事实顺序，因此 Goal/Plan 写入必须失败关闭，不能只写
     * 查询投影后假装具备恢复能力。</p>
     */
    long lockEventLogHead(UUID threadId) {
        List<ThreadHead> rows = jdbcTemplate.query(
                """
                SELECT rollout_mode, rollout_head_sequence
                FROM agent_thread WHERE id = ? FOR UPDATE
                """,
                (resultSet, rowNumber) -> new ThreadHead(
                        resultSet.getString("rollout_mode"),
                        resultSet.getLong("rollout_head_sequence")
                ),
                threadId.toString()
        );
        if (rows.size() != 1) {
            throw new IllegalArgumentException("Thread 不存在");
        }
        ThreadHead head = rows.getFirst();
        if (!"EVENT_LOG".equals(head.rolloutMode())) {
            throw new IllegalStateException("Legacy Thread 不能写入 Goal 或 Plan 投影");
        }
        return head.rolloutHeadSequence();
    }

    /** 在已锁定 head 的同一事务中追加一条 EVENT_MESSAGE，并返回分配的 sequence。 */
    long append(
            UUID threadId,
            long expectedHead,
            UUID eventId,
            UUID turnId,
            UUID taskId,
            int originTaskAttempt,
            StableRolloutPayload payload,
            Instant createdAt
    ) {
        return rolloutAppender.append(new RolloutAppendBatch(
                threadId,
                expectedHead,
                List.of(new RolloutRecordDraft(
                        eventId,
                        turnId,
                        taskId,
                        null,
                        null,
                        originTaskAttempt,
                        RolloutRecordType.EVENT_MESSAGE,
                        1,
                        payload,
                        createdAt
                ))
        )).newHeadSequence();
    }

    /** 按全局幂等 eventId 查询已经提交的稳定 Rollout 载荷。 */
    Optional<PersistedStableEvent> findStableEvent(UUID eventId) {
        List<PersistedStableEvent> rows = jdbcTemplate.query(
                """
                SELECT thread_id, payload_type, payload_version,
                       payload_content, payload_sha256
                FROM agent_rollout_record
                WHERE event_id = ? AND record_type = 'EVENT_MESSAGE'
                """,
                (resultSet, rowNumber) -> new PersistedStableEvent(
                        UUID.fromString(resultSet.getString("thread_id")),
                        new StableRolloutPayload(
                                resultSet.getString("payload_type"),
                                resultSet.getInt("payload_version"),
                                resultSet.getString("payload_content"),
                                resultSet.getString("payload_sha256")
                        )
                ),
                eventId.toString()
        );
        if (rows.size() > 1) {
            throw new IllegalStateException("同一 eventId 存在多条 canonical Rollout");
        }
        return rows.stream().findFirst();
    }

    /** 保存 Thread 行锁读取到的 Rollout 模式和 head。 */
    private record ThreadHead(String rolloutMode, long rolloutHeadSequence) {
    }

    /** 保存已提交幂等事件的 Thread 与稳定载荷。 */
    record PersistedStableEvent(UUID threadId, StableRolloutPayload payload) {

        /** 校验事件关联 Thread 和载荷存在。 */
        PersistedStableEvent {
            Objects.requireNonNull(threadId, "threadId 不能为空");
            Objects.requireNonNull(payload, "payload 不能为空");
        }
    }
}
