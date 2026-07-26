package dev.infinityagent.governance;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.model.output.ModelUsage;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 集中执行任务准入、Token/成本记账、安全审计和模型发布门禁。
 *
 * <p>多租户、计费、灰度与 K8s 部署属于 Infinity 生产工程适配；Codex 公开 Core
 * 能直接对齐的是根树共享预算、结构化遥测和最小凭证暴露原则。</p>
 */
public final class ProductionGovernance {
    private final GovernanceStore store;
    private final GovernancePolicy policy;
    private final Clock clock;

    /**
     * 创建生产治理服务。
     */
    public ProductionGovernance(
            GovernanceStore store,
            GovernancePolicy policy,
            Clock clock
    ) {
        this.store = Objects.requireNonNull(store, "store 不能为空");
        this.policy = Objects.requireNonNull(policy, "policy 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
    }

    /**
     * 在创建 Runtime Task 前申请租户并发和每日预算租约。
     *
     * @param tenantRef 租户
     * @param taskId 稳定 Task 标识
     */
    public void admitTask(TenantRef tenantRef, UUID taskId) {
        GovernancePolicy.Limits limits = policy.limits(tenantRef);
        Instant now = clock.instant();
        boolean admitted = store.tryReserveTask(
                tenantRef,
                taskId,
                limits,
                now,
                now.plus(limits.maximumTaskDuration())
        );
        if (!admitted) {
            throw new IllegalStateException("租户任务并发、Token 或成本配额已达到上限");
        }
        store.appendAudit(new GovernanceAudit(
                deterministicAuditId(taskId, "TASK_ADMITTED"),
                tenantRef,
                null,
                taskId,
                null,
                "TASK_ADMITTED",
                Map.of(),
                now
        ));
    }

    /**
     * 释放任务配额租约。
     */
    public void releaseTask(TenantRef tenantRef, UUID taskId) {
        store.releaseTask(tenantRef, taskId);
    }

    /**
     * 幂等累计一次模型尝试用量，供后续准入判断剩余额度。
     *
     * @param usageId 模型尝试幂等标识
     * @param tenantRef 租户
     * @param modelRef 模型
     * @param usage Token 用量
     */
    public void recordModelUsage(
            UUID usageId,
            TenantRef tenantRef,
            ModelRef modelRef,
            ModelUsage usage
    ) {
        long costMicros = policy.estimateCostMicros(modelRef, usage);
        store.recordUsage(
                usageId,
                tenantRef,
                modelRef,
                usage,
                costMicros,
                clock.instant()
        );
    }

    /**
     * 保存固定评测证据。
     */
    public void recordEvaluation(GovernanceStore.EvaluationEvidence evidence) {
        store.saveEvaluation(evidence);
    }

    /**
     * 只有通过且与候选指纹完全匹配的固定评测证据才能激活发布。
     */
    public void activateRelease(GovernanceStore.ModelRelease release) {
        GovernanceStore.EvaluationEvidence evidence = store
                .findEvaluation(release.evidenceId())
                .orElseThrow(() -> new IllegalStateException("模型发布缺少固定评测证据"));
        if (!evidence.passed()
                || !evidence.tenantRef().equals(release.tenantRef())
                || !evidence.candidateFingerprint().equals(release.candidateFingerprint())) {
            throw new IllegalStateException("固定评测证据未通过或与候选指纹不匹配");
        }
        if (!release.active()) {
            throw new IllegalArgumentException("激活发布必须携带 active=true");
        }
        store.activateRelease(release);
    }

    /**
     * 把历史上已经通过门禁的发布重新激活，实现显式回滚。
     */
    public void rollback(TenantRef tenantRef, UUID releaseId) {
        GovernanceStore.ModelRelease previous = store.releases(tenantRef).stream()
                .filter(release -> release.id().equals(releaseId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("租户不存在目标历史发布"));
        activateRelease(new GovernanceStore.ModelRelease(
                UUID.randomUUID(),
                tenantRef,
                previous.candidateFingerprint(),
                previous.evidenceId(),
                100,
                true,
                clock.instant()
        ));
    }

    /**
     * 根据 Task 与事件类型生成可重复写入的审计标识。
     */
    private static UUID deterministicAuditId(UUID taskId, String eventType) {
        return UUID.nameUUIDFromBytes(
                (taskId + "\n" + eventType).getBytes(java.nio.charset.StandardCharsets.UTF_8)
        );
    }
}
