package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.governance.GovernanceAudit;
import dev.infinityagent.governance.GovernancePolicy;
import dev.infinityagent.governance.GovernanceStore;
import dev.infinityagent.model.output.ModelUsage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 使用 MySQL 行锁和幂等事件表实现生产治理事实。
 */
public final class MySqlGovernanceStore implements GovernanceStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final JsonMapper jsonMapper;

    /**
     * 创建 MySQL 生产治理存储。
     */
    public MySqlGovernanceStore(
            JdbcTemplate jdbc,
            TransactionTemplate transactions,
            JsonMapper jsonMapper
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为空");
        this.transactions = Objects.requireNonNull(transactions, "transactions 不能为空");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
    }

    /**
     * 锁定租户当日用量行，清理过期租约并原子申请并发槽位。
     */
    @Override
    public boolean tryReserveTask(
            TenantRef tenantRef,
            UUID taskId,
            GovernancePolicy.Limits limits,
            Instant now,
            Instant expiresAt
    ) {
        Boolean admitted = transactions.execute(status -> {
            LocalDate date = LocalDate.ofInstant(now, ZoneOffset.UTC);
            ensureDailyUsage(tenantRef, date, now);
            UsageSnapshot current = jdbc.queryForObject(
                    """
                    SELECT input_tokens, output_tokens, cost_micros
                    FROM governance_daily_usage
                    WHERE tenant_id = ? AND usage_date = ?
                    FOR UPDATE
                    """,
                    (result, row) -> new UsageSnapshot(
                            result.getLong("input_tokens"),
                            result.getLong("output_tokens"),
                            result.getLong("cost_micros")
                    ),
                    tenantRef.value(),
                    Date.valueOf(date)
            );
            Integer existing = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM governance_task_reservation WHERE task_id = ?",
                    Integer.class,
                    taskId.toString()
            );
            if (existing != null && existing > 0) {
                return true;
            }
            Integer active = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM governance_task_reservation WHERE tenant_id = ?",
                    Integer.class,
                    tenantRef.value()
            );
            if (current == null
                    || active == null
                    || active >= limits.maximumConcurrentTasks()
                    || current.inputTokens() >= limits.dailyInputTokens()
                    || current.outputTokens() >= limits.dailyOutputTokens()
                    || current.costMicros() >= limits.dailyCostMicros()) {
                return false;
            }
            return jdbc.update(
                    "INSERT INTO governance_task_reservation("
                            + "task_id, tenant_id, expires_at, created_at"
                            + ") VALUES (?, ?, ?, ?)",
                    taskId.toString(),
                    tenantRef.value(),
                    timestamp(expiresAt),
                    timestamp(now)
            ) == 1;
        });
        return Boolean.TRUE.equals(admitted);
    }

    /**
     * 幂等释放同租户任务配额租约。
     */
    @Override
    public void releaseTask(TenantRef tenantRef, UUID taskId) {
        jdbc.update(
                "DELETE FROM governance_task_reservation WHERE task_id = ? AND tenant_id = ?",
                taskId.toString(),
                tenantRef.value()
        );
    }

    /**
     * 查询已经达到治理截止时间的任务租约，供截止时间监视器请求 Runtime 中断。
     */
    @Override
    public List<TaskReservation> listExpiredTaskReservations(Instant now, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("过期租约查询数量必须为正数");
        }
        return jdbc.query(
                """
                SELECT task_id, tenant_id, expires_at
                FROM governance_task_reservation
                WHERE expires_at <= ?
                ORDER BY expires_at, task_id
                LIMIT ?
                """,
                (result, row) -> new TaskReservation(
                        UUID.fromString(result.getString("task_id")),
                        new TenantRef(result.getString("tenant_id")),
                        result.getTimestamp("expires_at").toInstant()
                ),
                timestamp(now),
                limit
        );
    }

    /**
     * 先写入幂等用量事件，再在同一事务累计当日用量。
     */
    @Override
    public void recordUsage(
            UUID usageId,
            TenantRef tenantRef,
            ModelRef modelRef,
            ModelUsage usage,
            long costMicros,
            Instant createdAt
    ) {
        transactions.executeWithoutResult(status -> {
            int inserted = jdbc.update(
                    """
                    INSERT IGNORE INTO governance_usage_event(
                        public_id, tenant_id, provider_id, model_id,
                        input_tokens, output_tokens, cost_micros, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    usageId.toString(),
                    tenantRef.value(),
                    modelRef.providerId(),
                    modelRef.modelId(),
                    usage.inputTokens(),
                    usage.outputTokens(),
                    costMicros,
                    timestamp(createdAt)
            );
            if (inserted == 0) {
                return;
            }
            LocalDate date = LocalDate.ofInstant(createdAt, ZoneOffset.UTC);
            ensureDailyUsage(tenantRef, date, createdAt);
            jdbc.update(
                    """
                    UPDATE governance_daily_usage
                    SET input_tokens = input_tokens + ?,
                        output_tokens = output_tokens + ?,
                        cost_micros = cost_micros + ?,
                        updated_at = ?
                    WHERE tenant_id = ? AND usage_date = ?
                    """,
                    usage.inputTokens(),
                    usage.outputTokens(),
                    costMicros,
                    timestamp(createdAt),
                    tenantRef.value(),
                    Date.valueOf(date)
            );
        });
    }

    /**
     * 查询租户指定自然日累计用量。
     */
    @Override
    public UsageSnapshot usage(TenantRef tenantRef, LocalDate date) {
        List<UsageSnapshot> values = jdbc.query(
                "SELECT input_tokens, output_tokens, cost_micros "
                        + "FROM governance_daily_usage WHERE tenant_id = ? AND usage_date = ?",
                (result, row) -> new UsageSnapshot(
                        result.getLong("input_tokens"),
                        result.getLong("output_tokens"),
                        result.getLong("cost_micros")
                ),
                tenantRef.value(),
                Date.valueOf(date)
        );
        return values.isEmpty() ? new UsageSnapshot(0, 0, 0) : values.get(0);
    }

    /**
     * 幂等写入不含敏感正文的安全审计事实。
     */
    @Override
    public void appendAudit(GovernanceAudit audit) {
        jdbc.update(
                """
                INSERT IGNORE INTO governance_audit(
                    public_id, tenant_id, thread_id, task_id, tool_call_id,
                    event_type, attributes_json, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                audit.publicId().toString(),
                audit.tenantRef().value(),
                uuidText(audit.threadId()),
                uuidText(audit.taskId()),
                audit.toolCallId(),
                audit.eventType(),
                encodeAttributes(audit.attributes()),
                timestamp(audit.createdAt())
        );
    }

    /**
     * 保存不可变评测证据。
     */
    @Override
    public void saveEvaluation(EvaluationEvidence evidence) {
        int inserted = jdbc.update(
                """
                INSERT IGNORE INTO governance_evaluation(
                    id, tenant_id, suite_hash, candidate_fingerprint, passed, created_at
                ) VALUES (?, ?, ?, ?, ?, ?)
                """,
                evidence.id().toString(),
                evidence.tenantRef().value(),
                evidence.suiteHash(),
                evidence.candidateFingerprint(),
                evidence.passed(),
                timestamp(evidence.createdAt())
        );
        if (inserted == 0) {
            EvaluationEvidence existing = findEvaluation(evidence.id()).orElseThrow();
            if (!existing.equals(evidence)) {
                throw new IllegalStateException("同一评测证据标识对应不同内容");
            }
        }
    }

    /**
     * 查询评测证据。
     */
    @Override
    public Optional<EvaluationEvidence> findEvaluation(UUID evidenceId) {
        List<EvaluationEvidence> values = jdbc.query(
                "SELECT * FROM governance_evaluation WHERE id = ?",
                (result, row) -> new EvaluationEvidence(
                        UUID.fromString(result.getString("id")),
                        new TenantRef(result.getString("tenant_id")),
                        result.getString("suite_hash"),
                        result.getString("candidate_fingerprint"),
                        result.getBoolean("passed"),
                        result.getTimestamp("created_at").toInstant()
                ),
                evidenceId.toString()
        );
        return values.stream().findFirst();
    }

    /**
     * 在同一事务停用旧发布并激活新发布。
     */
    @Override
    public void activateRelease(ModelRelease release) {
        transactions.executeWithoutResult(status -> {
            jdbc.update(
                    "UPDATE governance_model_release SET active = FALSE "
                            + "WHERE tenant_id = ? AND active = TRUE",
                    release.tenantRef().value()
            );
            jdbc.update(
                    """
                    INSERT INTO governance_model_release(
                        id, tenant_id, candidate_fingerprint, evidence_id,
                        rollout_percentage, active, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    release.id().toString(),
                    release.tenantRef().value(),
                    release.candidateFingerprint(),
                    release.evidenceId().toString(),
                    release.rolloutPercentage(),
                    release.active(),
                    timestamp(release.createdAt())
            );
        });
    }

    /**
     * 查询租户当前激活发布。
     */
    @Override
    public Optional<ModelRelease> activeRelease(TenantRef tenantRef) {
        return releases(tenantRef).stream().filter(ModelRelease::active).findFirst();
    }

    /**
     * 查询租户历史发布。
     */
    @Override
    public List<ModelRelease> releases(TenantRef tenantRef) {
        return jdbc.query(
                "SELECT * FROM governance_model_release WHERE tenant_id = ? ORDER BY created_at",
                (result, row) -> new ModelRelease(
                        UUID.fromString(result.getString("id")),
                        new TenantRef(result.getString("tenant_id")),
                        result.getString("candidate_fingerprint"),
                        UUID.fromString(result.getString("evidence_id")),
                        result.getInt("rollout_percentage"),
                        result.getBoolean("active"),
                        result.getTimestamp("created_at").toInstant()
                ),
                tenantRef.value()
        );
    }

    /**
     * 幂等创建每日累计行。
     */
    private void ensureDailyUsage(TenantRef tenantRef, LocalDate date, Instant now) {
        jdbc.update(
                "INSERT IGNORE INTO governance_daily_usage("
                        + "tenant_id, usage_date, input_tokens, output_tokens, cost_micros, updated_at"
                        + ") VALUES (?, ?, 0, 0, 0, ?)",
                tenantRef.value(),
                Date.valueOf(date),
                timestamp(now)
        );
    }

    /**
     * 使用 Jackson 3 编码安全审计属性。
     */
    private String encodeAttributes(Map<String, String> attributes) {
        try {
            return jsonMapper.writeValueAsString(attributes);
        } catch (tools.jackson.core.JacksonException failure) {
            throw new IllegalArgumentException("审计属性无法编码", failure);
        }
    }

    /**
     * 把可选 UUID 转为 JDBC 文本。
     */
    private static String uuidText(UUID value) {
        return value == null ? null : value.toString();
    }

    /**
     * 把 Instant 转为 JDBC 时间戳。
     */
    private static Timestamp timestamp(Instant value) {
        return Timestamp.from(value);
    }
}
