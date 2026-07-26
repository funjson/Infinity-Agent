package dev.infinityagent.governance;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.model.output.ModelUsage;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 提供单进程测试和本地开发使用的线程安全生产治理存储。
 */
public final class InMemoryGovernanceStore implements GovernanceStore {
    private final Map<UUID, Reservation> reservations = new HashMap<>();
    private final Set<UUID> usageIds = new HashSet<>();
    private final Map<UsageKey, UsageSnapshot> usage = new HashMap<>();
    private final Map<UUID, GovernanceAudit> audits = new HashMap<>();
    private final Map<UUID, EvaluationEvidence> evaluations = new HashMap<>();
    private final Map<UUID, ModelRelease> releaseById = new HashMap<>();

    /**
     * 清除过期租约后原子校验并发和每日用量限制。
     */
    @Override
    public synchronized boolean tryReserveTask(
            TenantRef tenantRef,
            UUID taskId,
            GovernancePolicy.Limits limits,
            Instant now,
            Instant expiresAt
    ) {
        Reservation existing = reservations.get(taskId);
        if (existing != null) {
            return existing.tenantRef().equals(tenantRef);
        }
        long active = reservations.values().stream()
                .filter(value -> value.tenantRef().equals(tenantRef))
                .count();
        UsageSnapshot current = usage(
                tenantRef,
                LocalDate.ofInstant(now, ZoneOffset.UTC)
        );
        if (active >= limits.maximumConcurrentTasks()
                || current.inputTokens() >= limits.dailyInputTokens()
                || current.outputTokens() >= limits.dailyOutputTokens()
                || current.costMicros() >= limits.dailyCostMicros()) {
            return false;
        }
        reservations.put(taskId, new Reservation(tenantRef, expiresAt));
        return true;
    }

    /**
     * 幂等释放同租户任务租约。
     */
    @Override
    public synchronized void releaseTask(TenantRef tenantRef, UUID taskId) {
        Reservation existing = reservations.get(taskId);
        if (existing != null && existing.tenantRef().equals(tenantRef)) {
            reservations.remove(taskId);
        }
    }

    /**
     * 返回截止时间已经到达的任务治理租约。
     */
    @Override
    public synchronized List<TaskReservation> listExpiredTaskReservations(
            Instant now,
            int limit
    ) {
        if (limit < 1) {
            throw new IllegalArgumentException("过期租约查询数量必须为正数");
        }
        return reservations.entrySet().stream()
                .filter(entry -> !entry.getValue().expiresAt().isAfter(now))
                .sorted(Map.Entry.comparingByValue(
                        java.util.Comparator.comparing(Reservation::expiresAt)
                ))
                .limit(limit)
                .map(entry -> new TaskReservation(
                        entry.getKey(),
                        entry.getValue().tenantRef(),
                        entry.getValue().expiresAt()
                ))
                .toList();
    }

    /**
     * 使用模型尝试标识去重后累计 UTC 自然日用量。
     */
    @Override
    public synchronized void recordUsage(
            UUID usageId,
            TenantRef tenantRef,
            ModelRef modelRef,
            ModelUsage modelUsage,
            long costMicros,
            Instant createdAt
    ) {
        if (!usageIds.add(usageId)) {
            return;
        }
        UsageKey key = new UsageKey(tenantRef, LocalDate.ofInstant(createdAt, ZoneOffset.UTC));
        UsageSnapshot current = usage.getOrDefault(key, new UsageSnapshot(0, 0, 0));
        usage.put(key, new UsageSnapshot(
                Math.addExact(current.inputTokens(), modelUsage.inputTokens()),
                Math.addExact(current.outputTokens(), modelUsage.outputTokens()),
                Math.addExact(current.costMicros(), costMicros)
        ));
    }

    /**
     * 查询 UTC 自然日累计用量。
     */
    @Override
    public synchronized UsageSnapshot usage(TenantRef tenantRef, LocalDate date) {
        return usage.getOrDefault(new UsageKey(tenantRef, date), new UsageSnapshot(0, 0, 0));
    }

    /**
     * 幂等追加安全审计事实。
     */
    @Override
    public synchronized void appendAudit(GovernanceAudit audit) {
        audits.putIfAbsent(audit.publicId(), audit);
    }

    /**
     * 保存不可变评测证据。
     */
    @Override
    public synchronized void saveEvaluation(EvaluationEvidence evidence) {
        EvaluationEvidence existing = evaluations.putIfAbsent(evidence.id(), evidence);
        if (existing != null && !existing.equals(evidence)) {
            throw new IllegalStateException("同一评测证据标识对应不同内容");
        }
    }

    /**
     * 查询评测证据。
     */
    @Override
    public synchronized Optional<EvaluationEvidence> findEvaluation(UUID evidenceId) {
        return Optional.ofNullable(evaluations.get(evidenceId));
    }

    /**
     * 激活发布并停用同租户此前的发布。
     */
    @Override
    public synchronized void activateRelease(ModelRelease release) {
        releaseById.replaceAll((id, current) ->
                current.tenantRef().equals(release.tenantRef()) && current.active()
                        ? new ModelRelease(
                                current.id(),
                                current.tenantRef(),
                                current.candidateFingerprint(),
                                current.evidenceId(),
                                current.rolloutPercentage(),
                                false,
                                current.createdAt()
                        )
                        : current
        );
        releaseById.put(release.id(), release);
    }

    /**
     * 查询租户当前激活发布。
     */
    @Override
    public synchronized Optional<ModelRelease> activeRelease(TenantRef tenantRef) {
        return releaseById.values().stream()
                .filter(release -> release.tenantRef().equals(tenantRef) && release.active())
                .findFirst();
    }

    /**
     * 查询租户历史发布。
     */
    @Override
    public synchronized List<ModelRelease> releases(TenantRef tenantRef) {
        List<ModelRelease> values = new ArrayList<>();
        releaseById.values().stream()
                .filter(release -> release.tenantRef().equals(tenantRef))
                .sorted(java.util.Comparator.comparing(ModelRelease::createdAt))
                .forEach(values::add);
        return List.copyOf(values);
    }

    /**
     * 保存任务配额租约的租户和过期时间。
     */
    private record Reservation(TenantRef tenantRef, Instant expiresAt) {
        /**
         * 校验租约字段。
         */
        private Reservation {
            if (tenantRef == null || expiresAt == null) {
                throw new IllegalArgumentException("治理租约字段不能为空");
            }
        }
    }

    /**
     * 保存租户与 UTC 自然日用量键。
     */
    private record UsageKey(TenantRef tenantRef, LocalDate date) {
        /**
         * 校验用量键。
         */
        private UsageKey {
            if (tenantRef == null || date == null) {
                throw new IllegalArgumentException("用量键字段不能为空");
            }
        }
    }
}
