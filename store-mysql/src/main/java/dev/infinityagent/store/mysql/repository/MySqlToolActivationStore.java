package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.runtime.tool.ToolActivationStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.ByteBuffer;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 使用 MySQL 幂等保存 Thread 级延迟工具激活集合。
 */
public final class MySqlToolActivationStore implements ToolActivationStore {
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    /** 创建延迟工具激活存储。 */
    public MySqlToolActivationStore(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate
    ) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate 不能为空");
        this.transactionTemplate = Objects.requireNonNull(
                transactionTemplate,
                "transactionTemplate 不能为空"
        );
    }

    /** 按名称排序返回激活集合。 */
    @Override
    public Set<String> listActivated(UUID threadId) {
        return new LinkedHashSet<>(jdbcTemplate.query(
                """
                SELECT tool_name FROM agent_tool_activation
                WHERE thread_id = ?
                ORDER BY tool_name
                """,
                (resultSet, row) -> resultSet.getString(1),
                bytes(threadId)
        ));
    }

    /** 返回排除指定来源 Step 后的激活工具。 */
    @Override
    public Set<String> listActivatedExcept(UUID threadId, UUID excludedStepId) {
        return new LinkedHashSet<>(jdbcTemplate.query(
                """
                SELECT tool_name FROM agent_tool_activation
                WHERE thread_id = ? AND source_step_id <> ?
                ORDER BY tool_name
                """,
                (resultSet, row) -> resultSet.getString(1),
                bytes(threadId),
                bytes(excludedStepId)
        ));
    }

    /** 在单事务中幂等激活一组工具，并保存首次激活来源 Step。 */
    @Override
    public void activate(
            UUID threadId,
            UUID sourceStepId,
            Set<String> toolNames,
            Instant now
    ) {
        transactionTemplate.executeWithoutResult(status -> {
            for (String toolName : toolNames) {
                jdbcTemplate.update(
                        """
                        INSERT IGNORE INTO agent_tool_activation (
                            thread_id, tool_name, source_step_id, activated_at
                        ) VALUES (?, ?, ?, ?)
                        """,
                        bytes(threadId),
                        requireName(toolName),
                        bytes(sourceStepId),
                        Timestamp.from(now)
                );
            }
        });
    }

    /** 校验工具名称。 */
    private static String requireName(String value) {
        String normalized = Objects.requireNonNull(value, "toolName 不能为空").strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("toolName 不能为空白");
        }
        return normalized;
    }

    /** 把 UUID 转为 BINARY(16)。 */
    private static byte[] bytes(UUID value) {
        ByteBuffer buffer = ByteBuffer.allocate(16);
        buffer.putLong(value.getMostSignificantBits());
        buffer.putLong(value.getLeastSignificantBits());
        return buffer.array();
    }
}
