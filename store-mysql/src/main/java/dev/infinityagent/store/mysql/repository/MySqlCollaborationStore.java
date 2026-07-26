package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.collaboration.CollaborationStore;
import dev.infinityagent.collaboration.MailboxEntry;
import dev.infinityagent.collaboration.SubagentNode;
import dev.infinityagent.collaboration.SubagentStatus;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 使用 MySQL 行锁实现跨控制面节点共享的子代理树和 Mailbox。
 */
public final class MySqlCollaborationStore implements CollaborationStore {
    private static final RowMapper<SubagentNode> NODE_MAPPER = (result, row) ->
            new SubagentNode(
                    UUID.fromString(result.getString("thread_id")),
                    UUID.fromString(result.getString("root_thread_id")),
                    UUID.fromString(result.getString("parent_thread_id")),
                    result.getString("canonical_path"),
                    result.getString("task_name"),
                    result.getInt("depth"),
                    new WorkspaceRef(
                            result.getString("workspace_id"),
                            result.getString("working_directory")
                    ),
                    SubagentStatus.valueOf(result.getString("status")),
                    result.getTimestamp("created_at").toInstant(),
                    result.getTimestamp("updated_at").toInstant()
            );
    private static final RowMapper<MailboxEntry> MAILBOX_MAPPER = (result, row) ->
            new MailboxEntry(
                    result.getLong("sequence_no"),
                    UUID.fromString(result.getString("public_id")),
                    UUID.fromString(result.getString("root_thread_id")),
                    UUID.fromString(result.getString("sender_thread_id")),
                    UUID.fromString(result.getString("target_thread_id")),
                    MailboxEntry.Kind.valueOf(result.getString("message_kind")),
                    result.getString("content"),
                    result.getTimestamp("created_at").toInstant()
            );
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    /**
     * 创建协作存储并固定 JDBC 与事务边界。
     */
    public MySqlCollaborationStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为空");
        this.transactions = Objects.requireNonNull(transactions, "transactions 不能为空");
    }

    /**
     * 锁定根树计数行，原子校验容量、深度和路径唯一性。
     */
    @Override
    public boolean reserve(SubagentNode node, int maximumAgents, int maximumDepth) {
        if (maximumAgents < 1 || maximumDepth < 1 || node.depth() > maximumDepth) {
            return false;
        }
        Boolean reserved = transactions.execute(status -> {
            ensureRoot(node.rootThreadId(), node.createdAt());
            Integer count = jdbc.queryForObject(
                    "SELECT total_agents FROM agent_collaboration_root "
                            + "WHERE root_thread_id = ? FOR UPDATE",
                    Integer.class,
                    node.rootThreadId().toString()
            );
            if (count == null || count >= maximumAgents) {
                return false;
            }
            int inserted = jdbc.update(
                    """
                    INSERT IGNORE INTO agent_subagent(
                        thread_id, root_thread_id, parent_thread_id, canonical_path,
                        task_name, depth, workspace_id, working_directory, status,
                        created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    node.threadId().toString(),
                    node.rootThreadId().toString(),
                    node.parentThreadId().toString(),
                    node.canonicalPath(),
                    node.taskName(),
                    node.depth(),
                    node.workspaceRef().workspaceId(),
                    node.workspaceRef().workingDirectory(),
                    node.status().name(),
                    timestamp(node.createdAt()),
                    timestamp(node.updatedAt())
            );
            if (inserted != 1) {
                return false;
            }
            jdbc.update(
                    "UPDATE agent_collaboration_root "
                            + "SET total_agents = total_agents + 1, updated_at = ? "
                            + "WHERE root_thread_id = ?",
                    timestamp(node.updatedAt()),
                    node.rootThreadId().toString()
            );
            return true;
        });
        return Boolean.TRUE.equals(reserved);
    }

    /**
     * 按 Thread 标识查询子代理。
     */
    @Override
    public Optional<SubagentNode> find(UUID threadId) {
        return first(jdbc.query(
                "SELECT * FROM agent_subagent WHERE thread_id = ?",
                NODE_MAPPER,
                threadId.toString()
        ));
    }

    /**
     * 返回全部子代理节点，供控制面启动阶段恢复动态工作区注册。
     */
    @Override
    public List<SubagentNode> listAll() {
        return jdbc.query(
                "SELECT * FROM agent_subagent ORDER BY created_at, canonical_path",
                NODE_MAPPER
        );
    }

    /**
     * 在根树内按 UUID 或规范路径解析目标。
     */
    @Override
    public Optional<SubagentNode> resolve(UUID rootThreadId, String target) {
        try {
            Optional<SubagentNode> byId = first(jdbc.query(
                    "SELECT * FROM agent_subagent WHERE root_thread_id = ? AND thread_id = ?",
                    NODE_MAPPER,
                    rootThreadId.toString(),
                    UUID.fromString(target).toString()
            ));
            if (byId.isPresent()) {
                return byId;
            }
        } catch (IllegalArgumentException ignored) {
            // 规范任务路径不是 UUID 属于正常输入分支，继续按路径查询。
        }
        return first(jdbc.query(
                "SELECT * FROM agent_subagent WHERE root_thread_id = ? AND canonical_path = ?",
                NODE_MAPPER,
                rootThreadId.toString(),
                target
        ));
    }

    /**
     * 查询根树中匹配路径前缀的子代理。
     */
    @Override
    public List<SubagentNode> list(UUID rootThreadId, String pathPrefix) {
        String normalized = pathPrefix == null ? "" : pathPrefix.strip();
        if (normalized.isEmpty()) {
            return jdbc.query(
                    "SELECT * FROM agent_subagent WHERE root_thread_id = ? "
                            + "ORDER BY canonical_path",
                    NODE_MAPPER,
                    rootThreadId.toString()
            );
        }
        return jdbc.query(
                "SELECT * FROM agent_subagent WHERE root_thread_id = ? "
                        + "AND canonical_path LIKE ? ESCAPE '!' ORDER BY canonical_path",
                NODE_MAPPER,
                rootThreadId.toString(),
                escapeLike(normalized) + "%"
        );
    }

    /**
     * 使用源状态集合构造条件更新，避免旧完成回调覆盖新任务状态。
     */
    @Override
    public boolean transition(
            UUID threadId,
            Set<SubagentStatus> expected,
            SubagentStatus target,
            Instant now
    ) {
        if (expected.isEmpty()) {
            return false;
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(expected.size(), "?"));
        List<Object> arguments = new java.util.ArrayList<>();
        arguments.add(target.name());
        arguments.add(timestamp(now));
        arguments.add(threadId.toString());
        expected.stream().map(Enum::name).forEach(arguments::add);
        return jdbc.update(
                "UPDATE agent_subagent SET status = ?, updated_at = ? "
                        + "WHERE thread_id = ? AND status IN (" + placeholders + ")",
                arguments.toArray()
        ) == 1;
    }

    /**
     * 锁定根树计数并原子申请执行许可。
     */
    @Override
    public boolean tryAcquireExecution(
            UUID rootThreadId,
            UUID threadId,
            int maximumConcurrent
    ) {
        if (maximumConcurrent < 1) {
            throw new IllegalArgumentException("子代理并发限制必须为正数");
        }
        Boolean acquired = transactions.execute(status -> {
            ensureRoot(rootThreadId, Instant.now());
            Integer active = jdbc.queryForObject(
                    "SELECT active_executions FROM agent_collaboration_root "
                            + "WHERE root_thread_id = ? FOR UPDATE",
                    Integer.class,
                    rootThreadId.toString()
            );
            Integer existing = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM agent_subagent_execution WHERE thread_id = ?",
                    Integer.class,
                    threadId.toString()
            );
            if (existing != null && existing > 0) {
                return true;
            }
            if (active == null || active >= maximumConcurrent) {
                return false;
            }
            jdbc.update(
                    "INSERT INTO agent_subagent_execution(thread_id, root_thread_id, acquired_at) "
                            + "VALUES (?, ?, ?)",
                    threadId.toString(),
                    rootThreadId.toString(),
                    timestamp(Instant.now())
            );
            jdbc.update(
                    "UPDATE agent_collaboration_root "
                            + "SET active_executions = active_executions + 1, updated_at = ? "
                            + "WHERE root_thread_id = ?",
                    timestamp(Instant.now()),
                    rootThreadId.toString()
            );
            return true;
        });
        return Boolean.TRUE.equals(acquired);
    }

    /**
     * 锁定根树计数并幂等释放执行许可。
     */
    @Override
    public void releaseExecution(UUID rootThreadId, UUID threadId) {
        transactions.executeWithoutResult(status -> {
            ensureRoot(rootThreadId, Instant.now());
            jdbc.queryForObject(
                    "SELECT active_executions FROM agent_collaboration_root "
                            + "WHERE root_thread_id = ? FOR UPDATE",
                    Integer.class,
                    rootThreadId.toString()
            );
            int deleted = jdbc.update(
                    "DELETE FROM agent_subagent_execution WHERE thread_id = ?",
                    threadId.toString()
            );
            if (deleted == 1) {
                jdbc.update(
                        "UPDATE agent_collaboration_root "
                                + "SET active_executions = GREATEST(active_executions - 1, 0), "
                                + "updated_at = ? WHERE root_thread_id = ?",
                        timestamp(Instant.now()),
                        rootThreadId.toString()
                );
            }
        });
    }

    /**
     * 使用公开标识幂等追加 Mailbox 消息。
     */
    @Override
    public MailboxEntry append(MailboxEntry entry) {
        jdbc.update(
                """
                INSERT IGNORE INTO agent_mailbox(
                    public_id, root_thread_id, sender_thread_id, target_thread_id,
                    message_kind, content, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                entry.publicId().toString(),
                entry.rootThreadId().toString(),
                entry.senderThreadId().toString(),
                entry.targetThreadId().toString(),
                entry.kind().name(),
                entry.content(),
                timestamp(entry.createdAt())
        );
        return first(jdbc.query(
                "SELECT * FROM agent_mailbox WHERE public_id = ?",
                MAILBOX_MAPPER,
                entry.publicId().toString()
        )).orElseThrow();
    }

    /**
     * 查询目标 Mailbox 游标之后的有序更新。
     */
    @Override
    public List<MailboxEntry> listAfter(UUID targetThreadId, long afterSequence) {
        return jdbc.query(
                "SELECT * FROM agent_mailbox WHERE target_thread_id = ? "
                        + "AND sequence_no > ? ORDER BY sequence_no",
                MAILBOX_MAPPER,
                targetThreadId.toString(),
                afterSequence
        );
    }

    /**
     * 幂等创建根树计数行。
     */
    private void ensureRoot(UUID rootThreadId, Instant now) {
        jdbc.update(
                "INSERT IGNORE INTO agent_collaboration_root("
                        + "root_thread_id, total_agents, active_executions, updated_at"
                        + ") VALUES (?, 0, 0, ?)",
                rootThreadId.toString(),
                timestamp(now)
        );
    }

    /**
     * 转义 LIKE 前缀中的通配符和转义字符。
     */
    private static String escapeLike(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    /**
     * 返回查询列表首项。
     */
    private static <T> Optional<T> first(List<T> values) {
        return values.isEmpty() ? Optional.empty() : Optional.of(values.get(0));
    }

    /**
     * 把 Instant 转为 JDBC 时间戳。
     */
    private static Timestamp timestamp(Instant value) {
        return Timestamp.from(value);
    }
}
