package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.policy.approval.ApprovalDecision;
import dev.infinityagent.policy.approval.ApprovalDecisionPort;
import dev.infinityagent.policy.approval.ApprovalDecisionResult;
import dev.infinityagent.policy.approval.ApprovalDecisionStatus;
import dev.infinityagent.policy.approval.ApprovalKey;
import dev.infinityagent.policy.approval.ApprovalOutcome;
import dev.infinityagent.policy.approval.ApprovalRequest;
import dev.infinityagent.policy.approval.ApprovalRequestPort;
import dev.infinityagent.policy.approval.ApprovalRequirement;
import dev.infinityagent.policy.approval.ApprovalScope;
import dev.infinityagent.policy.authorization.PermissionKind;
import dev.infinityagent.policy.authorization.RequestedPermission;
import dev.infinityagent.rollout.model.RolloutRecordDraft;
import dev.infinityagent.rollout.model.RolloutRecordType;
import dev.infinityagent.rollout.model.StableRolloutPayload;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 使用 MySQL 原子持久化 Tool Approval 与 Task 挂起、恢复状态。
 *
 * <p>Codex 本地运行时通过审批请求暂停工具派发。Infinity 的控制面和 Worker 可以跨进程，
 * 因此把请求、决定、Task/Turn/Thread 状态、canonical Rollout、Item 和 Outbox 放在同一
 * InnoDB 事务中；这是 <strong>Infinity 工程适配</strong>。</p>
 */
public final class MySqlApprovalStore implements ApprovalRequestPort, ApprovalDecisionPort {
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final MySqlRolloutAppender rolloutAppender;

    /** 创建审批存储。 */
    public MySqlApprovalStore(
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
     * 幂等创建待审批请求，并把仍在运行的聚合推进到 WAITING_APPROVAL。
     */
    @Override
    public ApprovalRequest savePending(ApprovalRequest request) {
        Objects.requireNonNull(request, "request 不能为空");
        ApprovalRequest result = transactionTemplate.execute(status -> savePendingInTransaction(request));
        if (result == null) {
            throw new IllegalStateException("Approval request transaction returned null");
        }
        return result;
    }

    /** 查询审批请求及其有序授权事实。 */
    @Override
    public Optional<ApprovalRequest> findById(UUID requestId) {
        Objects.requireNonNull(requestId, "requestId 不能为空");
        return findRequest(requestId, false);
    }

    /**
     * 原子写入审批决定；批准或拒绝会重新排队同一 Task，取消会终结当前 Turn。
     */
    @Override
    public ApprovalDecisionResult decide(ApprovalDecision decision, int expectedTaskAttempt) {
        Objects.requireNonNull(decision, "decision 不能为空");
        if (expectedTaskAttempt <= 0) {
            throw new IllegalArgumentException("expectedTaskAttempt 必须大于零");
        }
        ApprovalDecisionResult result = transactionTemplate.execute(
                status -> decideInTransaction(decision, expectedTaskAttempt)
        );
        if (result == null) {
            throw new IllegalStateException("Approval decision transaction returned null");
        }
        return result;
    }

    /** 查询已经生效的审批决定。 */
    @Override
    public Optional<ApprovalDecision> findByRequestId(UUID requestId) {
        Objects.requireNonNull(requestId, "requestId 不能为空");
        List<ApprovalDecision> decisions = jdbcTemplate.query(
                """
                SELECT decision_outcome, decision_scope, decided_by, decided_at
                FROM agent_approval_request
                WHERE id = ? AND request_status = 'DECIDED'
                """,
                (resultSet, rowNumber) -> new ApprovalDecision(
                        requestId,
                        ApprovalOutcome.valueOf(resultSet.getString("decision_outcome")),
                        ApprovalScope.valueOf(resultSet.getString("decision_scope")),
                        resultSet.getString("decided_by"),
                        resultSet.getTimestamp("decided_at").toInstant()
                ),
                requestId.toString()
        );
        return decisions.stream().findFirst();
    }

    /** 在事务中插入或验证语义完全相同的请求。 */
    private ApprovalRequest savePendingInTransaction(ApprovalRequest request) {
        Optional<ApprovalRequest> existing = findRequest(request.id(), true);
        if (existing.isPresent()) {
            ApprovalRequest persisted = existing.orElseThrow();
            if (!sameBinding(persisted, request)) {
                throw new IllegalStateException("Approval request id was reused with different facts");
            }
            return persisted;
        }

        TaskBinding task = lockTask(request.taskId());
        if (task.attempt() != request.taskAttempt()
                || !task.threadId().equals(request.threadId())
                || !task.turnId().equals(request.turnId())
                || !"RUNNING".equals(task.status())) {
            throw new IllegalStateException("Approval request does not match a running task attempt");
        }
        insertRequest(request);
        insertRequirement(request);
        int taskUpdated = jdbcTemplate.update(
                """
                UPDATE agent_task SET status = 'WAITING_APPROVAL', updated_at = ?
                WHERE id = ? AND attempt = ? AND status = 'RUNNING'
                """,
                Timestamp.from(request.createdAt()),
                request.taskId().toString(),
                request.taskAttempt()
        );
        if (taskUpdated != 1) {
            throw new IllegalStateException("Task changed while creating approval request");
        }
        requireSingleRow(jdbcTemplate.update(
                "UPDATE agent_turn SET status = 'WAITING_APPROVAL', updated_at = ? WHERE id = ?",
                Timestamp.from(request.createdAt()),
                request.turnId().toString()
        ), "turn");
        requireSingleRow(jdbcTemplate.update(
                """
                UPDATE agent_thread
                SET status = 'WAITING_APPROVAL', version = version + 1, updated_at = ?
                WHERE id = ? AND active_task_id = ?
                """,
                Timestamp.from(request.createdAt()),
                request.threadId().toString(),
                request.taskId().toString()
        ), "thread");
        appendApprovalEvent(
                request,
                request.id(),
                "approval.requested",
                "PENDING",
                request.createdAt(),
                "APPROVAL_REQUESTED"
        );
        return request;
    }

    /** 在行锁内裁决首次、幂等和冲突决定。 */
    private ApprovalDecisionResult decideInTransaction(
            ApprovalDecision decision,
            int expectedTaskAttempt
    ) {
        ApprovalRow row = lockApproval(decision.requestId());
        if (row == null) {
            return new ApprovalDecisionResult(ApprovalDecisionStatus.REQUEST_NOT_FOUND, null);
        }
        if (row.taskAttempt() != expectedTaskAttempt) {
            return new ApprovalDecisionResult(ApprovalDecisionStatus.STALE_ATTEMPT, null);
        }
        if ("DECIDED".equals(row.requestStatus())) {
            ApprovalDecision existing = readDecision(decision.requestId()).orElseThrow();
            ApprovalDecisionStatus status = sameDecision(existing, decision)
                    ? ApprovalDecisionStatus.ALREADY_APPLIED
                    : ApprovalDecisionStatus.CONFLICT;
            return new ApprovalDecisionResult(status, existing);
        }

        TaskBinding task = lockTask(row.taskId());
        if (task.attempt() != expectedTaskAttempt
                || !"WAITING_APPROVAL".equals(task.status())) {
            return new ApprovalDecisionResult(ApprovalDecisionStatus.STALE_ATTEMPT, null);
        }
        requireSingleRow(jdbcTemplate.update(
                """
                UPDATE agent_approval_request
                SET request_status = 'DECIDED', decision_outcome = ?, decision_scope = ?,
                    decided_by = ?, decided_at = ?
                WHERE id = ? AND request_status = 'PENDING'
                """,
                decision.outcome().name(),
                decision.scope().name(),
                decision.decidedBy(),
                Timestamp.from(decision.decidedAt()),
                decision.requestId().toString()
        ), "approval");

        if (decision.outcome() == ApprovalOutcome.CANCEL) {
            finalizeCancelledTask(row, decision.decidedAt());
        } else {
            queueApprovedTask(row, decision.decidedAt());
        }
        ApprovalRequest request = findRequest(decision.requestId(), false).orElseThrow();
        UUID eventId = UUID.nameUUIDFromBytes(
                ("approval-decision:" + decision.requestId()).getBytes(StandardCharsets.UTF_8)
        );
        appendApprovalEvent(
                request,
                eventId,
                "approval.decided",
                decision.outcome().name(),
                decision.decidedAt(),
                "APPROVAL_DECIDED"
        );
        return new ApprovalDecisionResult(ApprovalDecisionStatus.APPLIED, decision);
    }

    /** 把批准或拒绝后的同一 Task 重新放入可恢复队列。 */
    private void queueApprovedTask(ApprovalRow row, Instant now) {
        requireSingleRow(jdbcTemplate.update(
                "UPDATE agent_task SET status = 'QUEUED', updated_at = ? WHERE id = ?",
                Timestamp.from(now), row.taskId().toString()
        ), "task");
        requireSingleRow(jdbcTemplate.update(
                "UPDATE agent_turn SET status = 'QUEUED', updated_at = ? WHERE id = ?",
                Timestamp.from(now), row.turnId().toString()
        ), "turn");
        requireSingleRow(jdbcTemplate.update(
                """
                UPDATE agent_thread
                SET status = 'RUNNING', version = version + 1, updated_at = ?
                WHERE id = ? AND active_task_id = ?
                """,
                Timestamp.from(now), row.threadId().toString(), row.taskId().toString()
        ), "thread");
    }

    /** 把取消决定收口为稳定 Turn/Task 终态并释放 Active Turn 槽位。 */
    private void finalizeCancelledTask(ApprovalRow row, Instant now) {
        requireSingleRow(jdbcTemplate.update(
                "UPDATE agent_task SET status = 'CANCELLED', lease_owner = NULL, "
                        + "lease_expires_at = NULL, updated_at = ? WHERE id = ?",
                Timestamp.from(now), row.taskId().toString()
        ), "task");
        requireSingleRow(jdbcTemplate.update(
                "UPDATE agent_turn SET status = 'CANCELLED', updated_at = ? WHERE id = ?",
                Timestamp.from(now), row.turnId().toString()
        ), "turn");
        requireSingleRow(jdbcTemplate.update(
                """
                UPDATE agent_thread
                SET status = 'IDLE', active_task_id = NULL,
                    version = version + 1, updated_at = ?
                WHERE id = ? AND active_task_id = ?
                """,
                Timestamp.from(now), row.threadId().toString(), row.taskId().toString()
        ), "thread");
    }

    /** 插入审批请求主体。 */
    private void insertRequest(ApprovalRequest request) {
        jdbcTemplate.update(
                """
                INSERT INTO agent_approval_request(
                    id, thread_id, turn_id, task_id, task_attempt, step_id, call_id,
                    tool_name, arguments_hash, workspace_revision,
                    permission_profile_fingerprint, suggested_scope, user_visible_summary,
                    request_status, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)
                """,
                request.id().toString(),
                request.threadId().toString(),
                request.turnId().toString(),
                request.taskId().toString(),
                request.taskAttempt(),
                request.stepId().toString(),
                request.callId(),
                request.toolName(),
                request.argumentsHash(),
                request.workspaceRevision(),
                request.permissionProfileFingerprint(),
                request.requirement().suggestedScope().name(),
                request.requirement().userVisibleSummary(),
                Timestamp.from(request.createdAt())
        );
    }

    /** 插入有序审批键与权限事实。 */
    private void insertRequirement(ApprovalRequest request) {
        for (int index = 0; index < request.requirement().keys().size(); index++) {
            ApprovalKey key = request.requirement().keys().get(index);
            jdbcTemplate.update(
                    "INSERT INTO agent_approval_key(request_id, key_order, key_namespace, key_value) "
                            + "VALUES (?, ?, ?, ?)",
                    request.id().toString(), index, key.namespace(), key.value()
            );
        }
        for (int index = 0; index < request.requirement().permissions().size(); index++) {
            RequestedPermission permission = request.requirement().permissions().get(index);
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_approval_permission(
                        request_id, permission_order, permission_kind,
                        permission_action, permission_resource
                    ) VALUES (?, ?, ?, ?, ?)
                    """,
                    request.id().toString(), index, permission.kind().name(),
                    permission.action(), permission.resource()
            );
        }
    }

    /** 读取完整请求；需要与写入竞争时获取请求行锁。 */
    private Optional<ApprovalRequest> findRequest(UUID requestId, boolean forUpdate) {
        String suffix = forUpdate ? " FOR UPDATE" : "";
        List<ApprovalRequestHeader> rows = jdbcTemplate.query(
                """
                SELECT thread_id, turn_id, task_id, task_attempt, step_id, call_id,
                       tool_name, arguments_hash, workspace_revision,
                       permission_profile_fingerprint, suggested_scope,
                       user_visible_summary, created_at
                FROM agent_approval_request WHERE id = ?
                """ + suffix,
                (resultSet, rowNumber) -> new ApprovalRequestHeader(
                        UUID.fromString(resultSet.getString("thread_id")),
                        UUID.fromString(resultSet.getString("turn_id")),
                        UUID.fromString(resultSet.getString("task_id")),
                        resultSet.getInt("task_attempt"),
                        UUID.fromString(resultSet.getString("step_id")),
                        resultSet.getString("call_id"),
                        resultSet.getString("tool_name"),
                        resultSet.getString("arguments_hash"),
                        resultSet.getString("workspace_revision"),
                        resultSet.getString("permission_profile_fingerprint"),
                        ApprovalScope.valueOf(resultSet.getString("suggested_scope")),
                        resultSet.getString("user_visible_summary"),
                        resultSet.getTimestamp("created_at").toInstant()
                ),
                requestId.toString()
        );
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        ApprovalRequestHeader row = rows.getFirst();
        List<ApprovalKey> keys = jdbcTemplate.query(
                "SELECT key_namespace, key_value FROM agent_approval_key "
                        + "WHERE request_id = ? ORDER BY key_order",
                (resultSet, rowNumber) -> new ApprovalKey(
                        resultSet.getString("key_namespace"),
                        resultSet.getString("key_value")
                ),
                requestId.toString()
        );
        List<RequestedPermission> permissions = jdbcTemplate.query(
                "SELECT permission_kind, permission_action, permission_resource "
                        + "FROM agent_approval_permission WHERE request_id = ? ORDER BY permission_order",
                (resultSet, rowNumber) -> new RequestedPermission(
                        PermissionKind.valueOf(resultSet.getString("permission_kind")),
                        resultSet.getString("permission_action"),
                        resultSet.getString("permission_resource")
                ),
                requestId.toString()
        );
        return Optional.of(new ApprovalRequest(
                requestId,
                row.threadId(),
                row.turnId(),
                row.taskId(),
                row.taskAttempt(),
                row.stepId(),
                row.callId(),
                row.toolName(),
                row.argumentsHash(),
                row.workspaceRevision(),
                row.permissionProfileFingerprint(),
                new ApprovalRequirement(keys, permissions, row.scope(), row.summary()),
                row.createdAt()
        ));
    }

    /** 锁定审批主体并读取任务关联。 */
    private ApprovalRow lockApproval(UUID requestId) {
        List<ApprovalRow> rows = jdbcTemplate.query(
                """
                SELECT thread_id, turn_id, task_id, task_attempt, step_id,
                       call_id, tool_name, request_status
                FROM agent_approval_request WHERE id = ? FOR UPDATE
                """,
                (resultSet, rowNumber) -> new ApprovalRow(
                        UUID.fromString(resultSet.getString("thread_id")),
                        UUID.fromString(resultSet.getString("turn_id")),
                        UUID.fromString(resultSet.getString("task_id")),
                        resultSet.getInt("task_attempt"),
                        UUID.fromString(resultSet.getString("step_id")),
                        resultSet.getString("call_id"),
                        resultSet.getString("tool_name"),
                        resultSet.getString("request_status")
                ),
                requestId.toString()
        );
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 锁定 Task attempt 与状态。 */
    private TaskBinding lockTask(UUID taskId) {
        List<TaskBinding> rows = jdbcTemplate.query(
                "SELECT thread_id, turn_id, attempt, status FROM agent_task WHERE id = ? FOR UPDATE",
                (resultSet, rowNumber) -> new TaskBinding(
                        UUID.fromString(resultSet.getString("thread_id")),
                        UUID.fromString(resultSet.getString("turn_id")),
                        resultSet.getInt("attempt"),
                        resultSet.getString("status")
                ),
                taskId.toString()
        );
        if (rows.size() != 1) {
            throw new IllegalStateException("Approval task does not exist");
        }
        return rows.getFirst();
    }

    /** 读取最终决定。 */
    private Optional<ApprovalDecision> readDecision(UUID requestId) {
        return findByRequestId(requestId);
    }

    /**
     * 在 canonical Rollout、Agent Item 和 Outbox 中追加不含权限正文的安全审批事件。
     */
    private void appendApprovalEvent(
            ApprovalRequest request,
            UUID eventId,
            String payloadType,
            String outcome,
            Instant now,
            String itemType
    ) {
        Long rolloutSequence = rolloutAppender.appendProjectionRecord(
                request.threadId(),
                new RolloutRecordDraft(
                        eventId,
                        request.turnId(),
                        request.taskId(),
                        request.stepId(),
                        null,
                        request.taskAttempt(),
                        RolloutRecordType.EVENT_MESSAGE,
                        1,
                        StableRolloutPayload.of(
                                payloadType,
                                1,
                                request.id() + "\n" + request.callId() + "\n"
                                        + request.toolName() + "\n" + outcome
                        ),
                        now
                )
        );
        String payload = "{\"approvalRequestId\":\"" + request.id()
                + "\",\"callId\":\"" + escape(request.callId())
                + "\",\"toolName\":\"" + escape(request.toolName())
                + "\",\"outcome\":\"" + escape(outcome) + "\"}";
        jdbcTemplate.update(
                """
                INSERT INTO agent_item(
                    public_id, thread_id, turn_id, task_id, task_attempt, step_id,
                    item_type, payload, created_at, rollout_sequence
                ) VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON), ?, ?)
                """,
                eventId.toString(), request.threadId().toString(), request.turnId().toString(),
                request.taskId().toString(), request.taskAttempt(), request.stepId().toString(),
                itemType, payload, Timestamp.from(now), rolloutSequence
        );
        Long itemSequence = jdbcTemplate.queryForObject(
                "SELECT sequence_no FROM agent_item WHERE public_id = ?",
                Long.class,
                eventId.toString()
        );
        if (itemSequence == null) {
            throw new IllegalStateException("Approval item sequence was not generated");
        }
        jdbcTemplate.update(
                """
                INSERT INTO agent_event_outbox(
                    event_id, thread_id, item_sequence, delivery_status, delivery_attempt,
                    available_at, created_at
                ) VALUES (?, ?, ?, 'PENDING', 0, ?, ?)
                """,
                eventId.toString(), request.threadId().toString(), itemSequence,
                Timestamp.from(now), Timestamp.from(now)
        );
    }

    /** 判断两次幂等请求是否绑定完全相同的授权事实。 */
    private static boolean sameBinding(ApprovalRequest left, ApprovalRequest right) {
        return left.threadId().equals(right.threadId())
                && left.turnId().equals(right.turnId())
                && left.taskId().equals(right.taskId())
                && left.taskAttempt() == right.taskAttempt()
                && left.stepId().equals(right.stepId())
                && left.callId().equals(right.callId())
                && left.toolName().equals(right.toolName())
                && left.argumentsHash().equals(right.argumentsHash())
                && left.workspaceRevision().equals(right.workspaceRevision())
                && left.permissionProfileFingerprint().equals(right.permissionProfileFingerprint())
                && left.requirement().equals(right.requirement());
    }

    /** 判断重试决定的业务语义是否与已持久化决定一致。 */
    private static boolean sameDecision(ApprovalDecision left, ApprovalDecision right) {
        return left.requestId().equals(right.requestId())
                && left.outcome() == right.outcome()
                && left.scope() == right.scope()
                && left.decidedBy().equals(right.decidedBy());
    }

    /** 校验事务条件写恰好命中一行。 */
    private static void requireSingleRow(int updated, String aggregate) {
        if (updated != 1) {
            throw new IllegalStateException("Approval transaction lost " + aggregate + " aggregate");
        }
    }

    /** 对客户端安全 JSON 中的普通标识做最小转义。 */
    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** 保存审批请求主体。 */
    private record ApprovalRequestHeader(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            int taskAttempt,
            UUID stepId,
            String callId,
            String toolName,
            String argumentsHash,
            String workspaceRevision,
            String permissionProfileFingerprint,
            ApprovalScope scope,
            String summary,
            Instant createdAt
    ) {
    }

    /** 保存审批请求锁定结果。 */
    private record ApprovalRow(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            int taskAttempt,
            UUID stepId,
            String callId,
            String toolName,
            String requestStatus
    ) {
    }

    /** 保存 Task 锁定结果。 */
    private record TaskBinding(UUID threadId, UUID turnId, int attempt, String status) {
    }
}
