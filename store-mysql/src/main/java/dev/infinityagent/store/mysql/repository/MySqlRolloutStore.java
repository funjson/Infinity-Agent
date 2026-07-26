package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.rollout.model.RolloutAppendBatch;
import dev.infinityagent.rollout.model.RolloutAppendResult;
import dev.infinityagent.rollout.model.RolloutPage;
import dev.infinityagent.rollout.model.RolloutRecord;
import dev.infinityagent.rollout.policy.RolloutPersistencePolicy;
import dev.infinityagent.rollout.replay.ReplayCheckpoint;
import dev.infinityagent.rollout.replay.ReplayState;
import dev.infinityagent.rollout.replay.RolloutReplayer;
import dev.infinityagent.rollout.store.RolloutStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 使用 MySQL InnoDB 实现 canonical Rollout 严格追加与 Replay 检查点端口。
 *
 * <p>该类型对外提供独立 Rollout 访问；Runtime 聚合投影仍通过
 * {@link MySqlAgentStateStore} 在同一事务内调用共享追加器，禁止先写 Rollout 再开启
 * 第二个事务更新领域状态。</p>
 */
public final class MySqlRolloutStore implements RolloutStore {
    private static final int MAX_PAGE_SIZE = 1_000;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final MySqlRolloutAppender appender;
    private final RolloutPersistencePolicy persistencePolicy;
    private final RolloutReplayer replayer = RolloutReplayer.strictVersionOne();

    /**
     * 创建 MySQL Rollout 存储。
     *
     * @param jdbcTemplate JDBC 模板
     * @param transactionTemplate 事务模板
     */
    public MySqlRolloutStore(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate
    ) {
        this(
                jdbcTemplate,
                transactionTemplate,
                RolloutPersistencePolicy.strictVersionOne()
        );
    }

    /**
     * 创建使用显式持久化准入策略的 MySQL Rollout 存储。
     *
     * @param jdbcTemplate JDBC 模板
     * @param transactionTemplate 事务模板
     * @param persistencePolicy envelope schema、记录类型与载荷预算策略
     */
    public MySqlRolloutStore(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate,
            RolloutPersistencePolicy persistencePolicy
    ) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.transactionTemplate = Objects.requireNonNull(
                transactionTemplate,
                "transactionTemplate must not be null"
        );
        this.persistencePolicy = Objects.requireNonNull(
                persistencePolicy,
                "persistencePolicy must not be null"
        );
        this.appender = new MySqlRolloutAppender(jdbcTemplate, persistencePolicy);
    }

    /**
     * 在 Thread 行锁保护下校验 expected head 并追加完整批次。
     */
    @Override
    public RolloutAppendResult append(RolloutAppendBatch batch) {
        // 公共 Store 在开启数据库事务前先拒绝未知 schema、超预算载荷和回滚标记；
        // Appender 会在真正写库前重复校验，以覆盖其他同事务聚合调用路径。
        persistencePolicy.validateOrdinaryAppend(batch);
        RolloutAppendResult result = transactionTemplate.execute(status -> appender.append(batch));
        if (result == null) {
            throw new IllegalStateException("Rollout append transaction returned no result");
        }
        return result;
    }

    /**
     * 按 Thread sequence 读取排他游标后的连续记录页。
     */
    @Override
    public RolloutPage readAfter(UUID threadId, long afterExclusive, int limit) {
        Objects.requireNonNull(threadId, "threadId must not be null");
        if (afterExclusive < 0 || limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid Rollout cursor or page size");
        }
        RolloutPage page = transactionTemplate.execute(
                status -> readPageInTransaction(threadId, afterExclusive, limit)
        );
        if (page == null) {
            throw new IllegalStateException("Rollout page transaction returned no result");
        }
        return page;
    }

    /**
     * 在同一事务中以共享锁捕获 head，并读取不超过该 head 的连续页面。
     *
     * <p>{@code thread_sequence <= capturedHead} 是并发追加下的必要硬边界。即使数据库隔离级别
     * 以后从 REPEATABLE READ 调整为 READ COMMITTED，页面也不会混入捕获 head 之后的新记录，
     * 因而 {@link RolloutPage#hasMore()} 始终只相对于返回的 head 计算。</p>
     */
    private RolloutPage readPageInTransaction(
            UUID threadId,
            long afterExclusive,
            int limit
    ) {
        long head = lockedHeadSequence(threadId);
        if (afterExclusive > head) {
            throw new IllegalArgumentException("Rollout cursor is ahead of captured head");
        }
        List<RolloutRecord> records = jdbcTemplate.query(
                MySqlRolloutAppender.rolloutSelect()
                        + " WHERE thread_id = ? AND thread_sequence > ? AND thread_sequence <= ?"
                        + " ORDER BY thread_sequence LIMIT ?",
                MySqlRolloutAppender::mapRecord,
                threadId.toString(),
                afterExclusive,
                head,
                limit
        );
        return new RolloutPage(threadId, afterExclusive, head, records);
    }

    /**
     * 使用共享行锁读取分页 head，阻止并发追加在本页查询完成前推进 Thread head。
     *
     * <p>显式 {@code sequence <= head} 仍然保留，因为行锁只保护 head 迁移，不应让页面正确性
     * 依赖数据库中永远不存在损坏或迁移残留的超前记录。</p>
     */
    private long lockedHeadSequence(UUID threadId) {
        List<Long> values = jdbcTemplate.query(
                "SELECT rollout_head_sequence FROM agent_thread WHERE id = ? FOR SHARE",
                (resultSet, rowNumber) -> resultSet.getLong(1),
                threadId.toString()
        );
        if (values.size() != 1) {
            throw new IllegalArgumentException("Unknown thread: " + threadId);
        }
        return values.getFirst();
    }

    /**
     * 返回 Thread 当前已提交的 canonical head。
     */
    @Override
    public long headSequence(UUID threadId) {
        Objects.requireNonNull(threadId, "threadId must not be null");
        List<Long> values = jdbcTemplate.query(
                "SELECT rollout_head_sequence FROM agent_thread WHERE id = ?",
                (resultSet, rowNumber) -> resultSet.getLong(1),
                threadId.toString()
        );
        if (values.size() != 1) {
            throw new IllegalArgumentException("Unknown thread: " + threadId);
        }
        return values.getFirst();
    }

    /**
     * 读取最近检查点，并从 canonical 前缀重新验证其投影摘要。
     *
     * <p>第一版 MySQL 适配只持久化检查点元数据，加载时从 canonical 前缀重建状态。
     * 这保持检查点可删除且不成为第二事实来源；后续可增加不可变快照对象优化性能。</p>
     */
    @Override
    public Optional<ReplayCheckpoint> loadLatestCheckpoint(
            UUID threadId,
            long atOrBeforeSequence
    ) {
        Objects.requireNonNull(threadId, "threadId must not be null");
        if (atOrBeforeSequence < 0) {
            throw new IllegalArgumentException("atOrBeforeSequence must not be negative");
        }
        List<CheckpointRow> rows = jdbcTemplate.query(
                """
                SELECT checkpoint_id, through_sequence, projection_version,
                       projection_hash, created_at
                FROM agent_replay_checkpoint
                WHERE thread_id = ? AND through_sequence <= ?
                ORDER BY through_sequence DESC
                LIMIT 1
                """,
                (resultSet, rowNumber) -> new CheckpointRow(
                        UUID.fromString(resultSet.getString("checkpoint_id")),
                        resultSet.getLong("through_sequence"),
                        resultSet.getInt("projection_version"),
                        resultSet.getString("projection_hash"),
                        resultSet.getTimestamp("created_at").toInstant()
                ),
                threadId.toString(),
                atOrBeforeSequence
        );
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        CheckpointRow row = rows.getFirst();
        List<RolloutRecord> prefix = jdbcTemplate.query(
                MySqlRolloutAppender.rolloutSelect()
                        + " WHERE thread_id = ? AND thread_sequence <= ? ORDER BY thread_sequence",
                MySqlRolloutAppender::mapRecord,
                threadId.toString(),
                row.throughSequence()
        );
        ReplayState state = replayer.replay(threadId, prefix);
        ReplayCheckpoint checkpoint = new ReplayCheckpoint(
                row.checkpointId(),
                threadId,
                row.throughSequence(),
                row.projectionVersion(),
                state,
                row.projectionHash(),
                row.createdAt()
        );
        return Optional.of(checkpoint);
    }

    /**
     * 幂等保存由纯 Replay 生成的检查点元数据。
     */
    @Override
    public void saveCheckpoint(ReplayCheckpoint checkpoint) {
        Objects.requireNonNull(checkpoint, "checkpoint must not be null");
        jdbcTemplate.update(
                """
                INSERT INTO agent_replay_checkpoint(
                    checkpoint_id, thread_id, through_sequence, projection_version,
                    projection_hash, created_at
                ) VALUES (?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    projection_hash = IF(
                        projection_hash = VALUES(projection_hash),
                        projection_hash,
                        NULL
                    )
                """,
                checkpoint.checkpointId().toString(),
                checkpoint.threadId().toString(),
                checkpoint.throughSequence(),
                checkpoint.projectionVersion(),
                checkpoint.projectionHash(),
                Timestamp.from(checkpoint.createdAt())
        );
    }

    /** 保存检查点表中的稳定元数据。 */
    private record CheckpointRow(
            UUID checkpointId,
            long throughSequence,
            int projectionVersion,
            String projectionHash,
            java.time.Instant createdAt
    ) {
    }
}
