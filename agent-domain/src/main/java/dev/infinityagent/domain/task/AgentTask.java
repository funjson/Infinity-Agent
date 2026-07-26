package dev.infinityagent.domain.task;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.model.TaskModelSnapshot;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示由调度器执行的一次持久化 Agent 任务，并保存模型快照、租约、恢复次数和进度。
 */
public record AgentTask(
        UUID id,
        UUID threadId,
        UUID turnId,
        TaskKind kind,
        TaskStatus status,
        TaskModelSnapshot modelSnapshot,
        int maxSteps,
        int maxOutputTokens,
        boolean parallelToolCalls,
        String configurationFingerprint,
        int attempt,
        int lastCompletedStep,
        String leaseOwner,
        Instant leaseExpiresAt,
        Instant createdAt,
        Instant updatedAt
) {
    /**
     * 校验任务的关联标识、预算、恢复次数、租约信息和生命周期时间。
     */
    public AgentTask {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(modelSnapshot, "modelSnapshot must not be null");
        configurationFingerprint = requireText(configurationFingerprint, "configurationFingerprint");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (maxSteps < 1 || maxOutputTokens < 1 || attempt < 1 || lastCompletedStep < 0) {
            throw new IllegalArgumentException("task limits and attempt counters are invalid");
        }
        if ((leaseOwner == null) != (leaseExpiresAt == null)) {
            throw new IllegalArgumentException("lease owner and expiration must be set together");
        }
    }
    /**
     * 创建尚未调度的普通 Agent 任务，并固定无凭证模型快照、预算与工具并行策略。
     *
     * <p>工作区修订不属于任务级事实。Runtime 只在真实模型采样 Step 前捕获世界状态，
     * 并把该 Step 使用的修订与完整快照一起持久化。</p>
     */
    public static AgentTask regular(
            UUID id,
            UUID threadId,
            UUID turnId,
            TaskModelSnapshot modelSnapshot,
            int maxSteps,
            int maxOutputTokens,
            boolean parallelToolCalls,
            String configurationFingerprint,
            Instant now
    ) {
        return create(
                id,
                threadId,
                turnId,
                TaskKind.REGULAR,
                modelSnapshot,
                maxSteps,
                maxOutputTokens,
                parallelToolCalls,
                configurationFingerprint,
                now
        );
    }

    /**
     * 创建指定 SessionTask 类型的尚未调度任务。
     */
    public static AgentTask create(
            UUID id,
            UUID threadId,
            UUID turnId,
            TaskKind kind,
            TaskModelSnapshot modelSnapshot,
            int maxSteps,
            int maxOutputTokens,
            boolean parallelToolCalls,
            String configurationFingerprint,
            Instant now
    ) {
        return new AgentTask(
                id,
                threadId,
                turnId,
                kind,
                TaskStatus.CREATED,
                modelSnapshot,
                maxSteps,
                maxOutputTokens,
                parallelToolCalls,
                configurationFingerprint,
                1,
                0,
                null,
                null,
                now,
                now
        );
    }
    /**
     * 基于当前不可变对象创建状态更新后的副本。
     */
    public AgentTask withStatus(TaskStatus newStatus, Instant now) {
        return copy(newStatus, attempt, lastCompletedStep, leaseOwner, leaseExpiresAt, now);
    }
    /**
     * 记录已经完成的最新步骤并返回任务副本。
     */
    public AgentTask completeStep(int stepNumber, Instant now) {
        return copy(status, attempt, Math.max(lastCompletedStep, stepNumber), leaseOwner,
                leaseExpiresAt, now);
    }
    /**
     * 增加恢复尝试次数并返回恢复状态的任务副本。
     */
    public AgentTask startRecovery(Instant now) {
        return copy(TaskStatus.RECOVERING, attempt + 1, lastCompletedStep, null, null, now);
    }
    /**
     * 附加任务租约并返回新的不可变任务副本。
     */
    public AgentTask withLease(String owner, Instant expiresAt, Instant now) {
        return copy(status, attempt, lastCompletedStep, requireText(owner, "owner"),
                Objects.requireNonNull(expiresAt, "expiresAt must not be null"), now);
    }
    /**
     * 移除任务租约并返回新的不可变任务副本。
     */
    public AgentTask withoutLease(Instant now) {
        return copy(status, attempt, lastCompletedStep, null, null, now);
    }
    /**
     * 判断任务租约在指定时间点是否仍然有效。
     */
    public boolean hasLiveLease(Instant now) {
        return leaseOwner != null && leaseExpiresAt != null && leaseExpiresAt.isAfter(now);
    }

    /**
     * 返回任务创建时冻结模型快照中的 Provider 与模型标识。
     *
     * @return 不随恢复节点配置变化的模型引用
     */
    public ModelRef modelRef() {
        return modelSnapshot.modelRef();
    }

    /**
     * 基于当前任务创建状态、恢复进度和租约信息更新后的不可变副本。
     */
    private AgentTask copy(
            TaskStatus newStatus,
            int newAttempt,
            int newLastCompletedStep,
            String newLeaseOwner,
            Instant newLeaseExpiresAt,
            Instant now
    ) {
        return new AgentTask(
                id,
                threadId,
                turnId,
                kind,
                newStatus,
                modelSnapshot,
                maxSteps,
                maxOutputTokens,
                parallelToolCalls,
                configurationFingerprint,
                newAttempt,
                newLastCompletedStep,
                newLeaseOwner,
                newLeaseExpiresAt,
                createdAt,
                now
        );
    }

    /**
     * 校验文本参数非空且去除首尾空白，校验失败时使用字段名称构造稳定异常。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return normalized;
    }
}
