package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.memory.model.MemoryCandidate;
import dev.infinityagent.memory.model.MemoryCandidateStatus;
import dev.infinityagent.memory.model.MemoryConsolidation;
import dev.infinityagent.memory.model.MemoryDocument;
import dev.infinityagent.memory.model.MemoryDocumentStatus;
import dev.infinityagent.memory.model.MemoryExtraction;
import dev.infinityagent.memory.spi.MemoryStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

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
 * 使用 MySQL 租约和事务实现两阶段长期记忆存储。
 *
 * <p>阶段一按候选独立认领，阶段二由单例租约串行安装全局文档投影。所有完成写入都把
 * lease owner 当作 fencing token，旧执行者的晚到结果不能覆盖新执行者。</p>
 */
public final class MySqlMemoryStore implements MemoryStore {
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    /** 创建 MySQL 长期记忆存储。 */
    public MySqlMemoryStore(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate
    ) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate 不能为空");
        this.transactionTemplate = Objects.requireNonNull(
                transactionTemplate,
                "transactionTemplate 不能为空"
        );
    }

    /** 幂等登记成功根 Task 的阶段一候选。 */
    @Override
    public void enqueue(UUID candidateId, UUID threadId, UUID taskId, Instant now) {
        Objects.requireNonNull(candidateId, "candidateId 不能为空");
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(now, "now 不能为空");
        jdbcTemplate.update(
                """
                INSERT IGNORE INTO agent_memory_candidate (
                    candidate_id, thread_id, task_id, candidate_status, attempt,
                    created_at, updated_at
                ) VALUES (?, ?, ?, 'PENDING', 0, ?, ?)
                """,
                bytes(candidateId), bytes(threadId), bytes(taskId), timestamp(now), timestamp(now)
        );
    }

    /** 使用 SKIP LOCKED 认领候选，避免多个控制面重复提取同一 Rollout。 */
    @Override
    public List<MemoryCandidate> claimCandidates(
            String owner,
            Instant now,
            Instant leaseExpiresAt,
            int limit
    ) {
        requireOwner(owner);
        if (limit < 1) {
            throw new IllegalArgumentException("limit 必须为正数");
        }
        List<MemoryCandidate> claimed = transactionTemplate.execute(status -> {
            List<UUID> ids = jdbcTemplate.query(
                    """
                    SELECT candidate_id
                    FROM agent_memory_candidate
                    WHERE candidate_status = 'PENDING'
                       OR (candidate_status = 'CLAIMED' AND lease_expires_at <= ?)
                    ORDER BY created_at, candidate_id
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                    """,
                    (resultSet, row) -> uuid(resultSet.getBytes(1)),
                    timestamp(now),
                    limit
            );
            List<MemoryCandidate> result = new ArrayList<>();
            for (UUID id : ids) {
                jdbcTemplate.update(
                        """
                        UPDATE agent_memory_candidate
                        SET candidate_status = 'CLAIMED',
                            attempt = attempt + 1,
                            lease_owner = ?,
                            lease_expires_at = ?,
                            updated_at = ?
                        WHERE candidate_id = ?
                        """,
                        owner, timestamp(leaseExpiresAt), timestamp(now), bytes(id)
                );
                result.add(findCandidate(id, true).orElseThrow());
            }
            return List.copyOf(result);
        });
        return claimed == null ? List.of() : claimed;
    }

    /** 仅允许当前 lease owner 提交结构化提取结果。 */
    @Override
    public boolean completeExtraction(
            UUID candidateId,
            String owner,
            MemoryExtraction extraction,
            Instant now
    ) {
        Objects.requireNonNull(extraction, "extraction 不能为空");
        return jdbcTemplate.update(
                """
                UPDATE agent_memory_candidate
                SET candidate_status = 'EXTRACTED',
                    raw_memory = ?,
                    rollout_summary = ?,
                    rollout_slug = ?,
                    source_citation = ?,
                    lease_owner = NULL,
                    lease_expires_at = NULL,
                    updated_at = ?
                WHERE candidate_id = ?
                  AND candidate_status = 'CLAIMED'
                  AND lease_owner = ?
                """,
                extraction.rawMemory(),
                extraction.rolloutSummary(),
                extraction.rolloutSlug(),
                extraction.sourceCitation(),
                timestamp(now),
                bytes(candidateId),
                requireOwner(owner)
        ) == 1;
    }

    /** 根据可重试性和尝试上限安全释放或终结阶段一候选。 */
    @Override
    public boolean completeWithoutOutput(
            UUID candidateId,
            String owner,
            boolean retryable,
            int maximumAttempts,
            Instant now
    ) {
        MemoryCandidate candidate = findCandidate(candidateId, false).orElse(null);
        if (candidate == null || candidate.status() != MemoryCandidateStatus.CLAIMED
                || !Objects.equals(candidate.leaseOwner(), owner)) {
            return false;
        }
        MemoryCandidateStatus next = retryable && candidate.attempt() < maximumAttempts
                ? MemoryCandidateStatus.PENDING
                : retryable ? MemoryCandidateStatus.FAILED : MemoryCandidateStatus.NO_OUTPUT;
        return jdbcTemplate.update(
                """
                UPDATE agent_memory_candidate
                SET candidate_status = ?, lease_owner = NULL, lease_expires_at = NULL,
                    updated_at = ?
                WHERE candidate_id = ? AND candidate_status = 'CLAIMED' AND lease_owner = ?
                """,
                next.name(), timestamp(now), bytes(candidateId), requireOwner(owner)
        ) == 1;
    }

    /** 原子获取或续约全局阶段二租约。 */
    @Override
    public boolean tryAcquireConsolidationLease(
            String owner,
            Instant now,
            Instant leaseExpiresAt
    ) {
        return jdbcTemplate.update(
                """
                UPDATE agent_memory_consolidation_lease
                SET lease_owner = ?, lease_expires_at = ?, updated_at = ?
                WHERE singleton_id = 1
                  AND (lease_owner IS NULL OR lease_expires_at <= ? OR lease_owner = ?)
                """,
                requireOwner(owner),
                timestamp(leaseExpiresAt),
                timestamp(now),
                timestamp(now),
                owner
        ) == 1;
    }

    /** 稳定列出尚未被阶段二消费的结构化提取结果。 */
    @Override
    public List<MemoryCandidate> listExtracted(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit 必须为正数");
        }
        return jdbcTemplate.query(
                candidateSelect()
                        + " WHERE candidate_status = 'EXTRACTED'"
                        + " ORDER BY created_at, candidate_id LIMIT ?",
                MySqlMemoryStore::mapCandidate,
                limit
        );
    }

    /** 返回全部长期记忆投影，供阶段二做全局去重和时效更新。 */
    @Override
    public List<MemoryDocument> listDocuments() {
        return jdbcTemplate.query(
                """
                SELECT memory_id, title, summary, detail, memory_status, revision, updated_at
                FROM agent_memory_document
                ORDER BY updated_at, memory_id
                """,
                (resultSet, row) -> mapDocument(resultSet)
        );
    }

    /**
     * 在全局租约和候选行锁保护下原子安装摘要、文档、引用并消费候选。
     */
    @Override
    public boolean installConsolidation(
            String owner,
            List<UUID> candidateIds,
            MemoryConsolidation consolidation,
            Instant now
    ) {
        requireOwner(owner);
        List<UUID> immutableIds = List.copyOf(candidateIds);
        Objects.requireNonNull(consolidation, "consolidation 不能为空");
        Boolean installed = transactionTemplate.execute(status -> {
            List<Integer> leases = jdbcTemplate.query(
                    """
                    SELECT singleton_id FROM agent_memory_consolidation_lease
                    WHERE singleton_id = 1 AND lease_owner = ? AND lease_expires_at > ?
                    FOR UPDATE
                    """,
                    (resultSet, row) -> resultSet.getInt(1),
                    owner,
                    timestamp(now)
            );
            if (leases.size() != 1 || immutableIds.isEmpty()) {
                return false;
            }
            for (UUID candidateId : immutableIds) {
                List<byte[]> candidates = jdbcTemplate.query(
                        """
                        SELECT candidate_id FROM agent_memory_candidate
                        WHERE candidate_id = ? AND candidate_status = 'EXTRACTED'
                        FOR UPDATE
                        """,
                        (resultSet, row) -> resultSet.getBytes(1),
                        bytes(candidateId)
                );
                if (candidates.size() != 1) {
                    return false;
                }
            }

            installSummary(consolidation.summary(), now);
            for (MemoryDocument document : consolidation.documents()) {
                installDocument(document);
            }
            for (UUID candidateId : immutableIds) {
                jdbcTemplate.update(
                        """
                        UPDATE agent_memory_candidate
                        SET candidate_status = 'CONSOLIDATED', updated_at = ?
                        WHERE candidate_id = ? AND candidate_status = 'EXTRACTED'
                        """,
                        timestamp(now),
                        bytes(candidateId)
                );
            }
            releaseConsolidationLease(owner, now);
            return true;
        });
        return Boolean.TRUE.equals(installed);
    }

    /** 仅允许当前 owner 释放阶段二租约。 */
    @Override
    public void releaseConsolidationLease(String owner, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE agent_memory_consolidation_lease
                SET lease_owner = NULL, lease_expires_at = NULL, updated_at = ?
                WHERE singleton_id = 1 AND lease_owner = ?
                """,
                timestamp(now),
                requireOwner(owner)
        );
    }

    /** 返回当前紧凑记忆路由摘要。 */
    @Override
    public String memorySummary() {
        List<String> values = jdbcTemplate.query(
                "SELECT summary FROM agent_memory_summary WHERE singleton_id = 1",
                (resultSet, row) -> resultSet.getString(1)
        );
        return values.isEmpty() ? "" : values.getFirst();
    }

    /** 使用可解释的数据库文本匹配搜索 ACTIVE 记忆。 */
    @Override
    public List<MemoryDocument> search(String query, int limit) {
        String normalized = Objects.requireNonNull(query, "query 不能为空").strip();
        if (normalized.isEmpty() || limit < 1) {
            throw new IllegalArgumentException("query 不能为空且 limit 必须为正数");
        }
        String pattern = "%" + normalized.replace("\\", "\\\\")
                .replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbcTemplate.query(
                """
                SELECT memory_id, title, summary, detail, memory_status, revision, updated_at
                FROM agent_memory_document
                WHERE memory_status = 'ACTIVE'
                  AND (title LIKE ? ESCAPE '\\\\' OR summary LIKE ? ESCAPE '\\\\'
                       OR detail LIKE ? ESCAPE '\\\\')
                ORDER BY updated_at DESC, memory_id
                LIMIT ?
                """,
                (resultSet, row) -> mapDocument(resultSet),
                pattern, pattern, pattern, limit
        );
    }

    /** 按标识读取 ACTIVE 或 STALE 记忆；RETIRED 不再暴露给模型。 */
    @Override
    public Optional<MemoryDocument> find(UUID memoryId) {
        List<MemoryDocument> values = jdbcTemplate.query(
                """
                SELECT memory_id, title, summary, detail, memory_status, revision, updated_at
                FROM agent_memory_document
                WHERE memory_id = ? AND memory_status <> 'RETIRED'
                """,
                (resultSet, row) -> mapDocument(resultSet),
                bytes(memoryId)
        );
        return values.stream().findFirst();
    }

    /** 安装或更新全局路由摘要。 */
    private void installSummary(String summary, Instant now) {
        jdbcTemplate.update(
                """
                INSERT INTO agent_memory_summary (singleton_id, summary, revision, updated_at)
                VALUES (1, ?, 1, ?)
                ON DUPLICATE KEY UPDATE
                    summary = VALUES(summary),
                    revision = revision + 1,
                    updated_at = VALUES(updated_at)
                """,
                summary,
                timestamp(now)
        );
    }

    /** 安装一份记忆文档及其有序来源引用。 */
    private void installDocument(MemoryDocument document) {
        jdbcTemplate.update(
                """
                INSERT INTO agent_memory_document (
                    memory_id, title, summary, detail, memory_status, revision, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    title = VALUES(title),
                    summary = VALUES(summary),
                    detail = VALUES(detail),
                    memory_status = VALUES(memory_status),
                    revision = VALUES(revision),
                    updated_at = VALUES(updated_at)
                """,
                bytes(document.memoryId()),
                document.title(),
                document.summary(),
                document.detail(),
                document.status().name(),
                document.revision(),
                timestamp(document.updatedAt())
        );
        jdbcTemplate.update(
                "DELETE FROM agent_memory_citation WHERE memory_id = ?",
                bytes(document.memoryId())
        );
        for (int index = 0; index < document.sourceCitations().size(); index++) {
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_memory_citation (
                        memory_id, ordinal_no, source_citation
                    ) VALUES (?, ?, ?)
                    """,
                    bytes(document.memoryId()),
                    index,
                    document.sourceCitations().get(index)
            );
        }
    }

    /** 查询候选；事务调用方可选择锁行。 */
    private Optional<MemoryCandidate> findCandidate(UUID candidateId, boolean forUpdate) {
        List<MemoryCandidate> values = jdbcTemplate.query(
                candidateSelect() + " WHERE candidate_id = ?" + (forUpdate ? " FOR UPDATE" : ""),
                MySqlMemoryStore::mapCandidate,
                bytes(candidateId)
        );
        return values.stream().findFirst();
    }

    /** 返回候选查询的稳定字段列表。 */
    private static String candidateSelect() {
        return """
                SELECT candidate_id, thread_id, task_id, candidate_status, attempt,
                       lease_owner, lease_expires_at, raw_memory, rollout_summary,
                       rollout_slug, source_citation, created_at, updated_at
                FROM agent_memory_candidate
                """;
    }

    /** 把候选行映射为领域对象。 */
    private static MemoryCandidate mapCandidate(ResultSet resultSet, int row) throws SQLException {
        MemoryExtraction extraction = resultSet.getString("raw_memory") == null
                ? null
                : new MemoryExtraction(
                        resultSet.getString("raw_memory"),
                        resultSet.getString("rollout_summary"),
                        resultSet.getString("rollout_slug"),
                        resultSet.getString("source_citation")
                );
        Timestamp expiresAt = resultSet.getTimestamp("lease_expires_at");
        return new MemoryCandidate(
                uuid(resultSet.getBytes("candidate_id")),
                uuid(resultSet.getBytes("thread_id")),
                uuid(resultSet.getBytes("task_id")),
                MemoryCandidateStatus.valueOf(resultSet.getString("candidate_status")),
                resultSet.getInt("attempt"),
                resultSet.getString("lease_owner"),
                expiresAt == null ? null : expiresAt.toInstant(),
                extraction,
                resultSet.getTimestamp("created_at").toInstant(),
                resultSet.getTimestamp("updated_at").toInstant()
        );
    }

    /** 把文档行及其有序来源映射为领域对象。 */
    private MemoryDocument mapDocument(ResultSet resultSet) throws SQLException {
        UUID memoryId = uuid(resultSet.getBytes("memory_id"));
        List<String> citations = jdbcTemplate.query(
                """
                SELECT source_citation FROM agent_memory_citation
                WHERE memory_id = ? ORDER BY ordinal_no
                """,
                (citationSet, row) -> citationSet.getString(1),
                bytes(memoryId)
        );
        return new MemoryDocument(
                memoryId,
                resultSet.getString("title"),
                resultSet.getString("summary"),
                resultSet.getString("detail"),
                citations,
                MemoryDocumentStatus.valueOf(resultSet.getString("memory_status")),
                resultSet.getLong("revision"),
                resultSet.getTimestamp("updated_at").toInstant()
        );
    }

    /** 校验 lease owner。 */
    private static String requireOwner(String owner) {
        String normalized = Objects.requireNonNull(owner, "owner 不能为空").strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("owner 不能为空白");
        }
        return normalized;
    }

    /** 把 UUID 转为 MySQL BINARY(16)。 */
    private static byte[] bytes(UUID value) {
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(16);
        buffer.putLong(value.getMostSignificantBits());
        buffer.putLong(value.getLeastSignificantBits());
        return buffer.array();
    }

    /** 把 MySQL BINARY(16) 转为 UUID。 */
    private static UUID uuid(byte[] value) {
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(value);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    /** 把 Instant 转为 JDBC Timestamp。 */
    private static Timestamp timestamp(Instant value) {
        return Timestamp.from(Objects.requireNonNull(value, "时间不能为空"));
    }
}
