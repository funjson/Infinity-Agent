package dev.infinityagent.governance;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.model.output.ModelUsage;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 定义配额租约、用量、安全审计、评测证据和模型发布的持久化边界。
 */
public interface GovernanceStore {
    /**
     * 原子校验每日用量与并发限制，并预留任务槽位。
     *
     * @param tenantRef 租户
     * @param taskId 任务
     * @param limits 限制快照
     * @param now 当前时间
     * @param expiresAt 租约过期时间
     * @return 获得或已经持有租约时返回 {@code true}
     */
    boolean tryReserveTask(
            TenantRef tenantRef,
            UUID taskId,
            GovernancePolicy.Limits limits,
            Instant now,
            Instant expiresAt
    );

    /**
     * 幂等释放任务配额租约。
     */
    void releaseTask(TenantRef tenantRef, UUID taskId);

    /**
     * 查询已经超过治理截止时间、仍未释放的任务租约。
     *
     * @param now 当前时间
     * @param limit 单次最大返回数
     * @return 按截止时间排序的过期租约
     */
    List<TaskReservation> listExpiredTaskReservations(Instant now, int limit);

    /**
     * 使用模型尝试幂等标识累计每日用量。
     */
    void recordUsage(
            UUID usageId,
            TenantRef tenantRef,
            ModelRef modelRef,
            ModelUsage usage,
            long costMicros,
            Instant createdAt
    );

    /**
     * 查询租户指定自然日的累计用量。
     */
    UsageSnapshot usage(TenantRef tenantRef, LocalDate date);

    /**
     * 幂等追加安全审计事实。
     */
    void appendAudit(GovernanceAudit audit);

    /**
     * 保存固定评测集产生的不可变证据。
     */
    void saveEvaluation(EvaluationEvidence evidence);

    /**
     * 按证据标识查询评测结果。
     */
    Optional<EvaluationEvidence> findEvaluation(UUID evidenceId);

    /**
     * 保存并激活一个已经通过门禁的模型发布。
     */
    void activateRelease(ModelRelease release);

    /**
     * 查询租户当前激活发布。
     */
    Optional<ModelRelease> activeRelease(TenantRef tenantRef);

    /**
     * 查询租户历史发布，供显式回滚选择。
     */
    List<ModelRelease> releases(TenantRef tenantRef);

    /**
     * 保存每日 Token 和成本累计。
     */
    record UsageSnapshot(long inputTokens, long outputTokens, long costMicros) {
        /**
         * 校验累计值不能为负数。
         */
        public UsageSnapshot {
            if (inputTokens < 0 || outputTokens < 0 || costMicros < 0) {
                throw new IllegalArgumentException("累计用量不能为负数");
            }
        }
    }

    /**
     * 保存治理层任务截止时间，不替代 Runtime 自身短租约。
     *
     * @param taskId Runtime Task
     * @param tenantRef 所属租户
     * @param expiresAt 治理截止时间
     */
    record TaskReservation(UUID taskId, TenantRef tenantRef, Instant expiresAt) {
        /**
         * 校验任务、租户和截止时间。
         */
        public TaskReservation {
            if (taskId == null || tenantRef == null || expiresAt == null) {
                throw new IllegalArgumentException("任务治理租约字段不能为空");
            }
        }
    }

    /**
     * 保存固定评测集、候选指纹和通过状态。
     */
    record EvaluationEvidence(
            UUID id,
            TenantRef tenantRef,
            String suiteHash,
            String candidateFingerprint,
            boolean passed,
            Instant createdAt
    ) {
        /**
         * 校验评测证据身份、哈希和时间。
         */
        public EvaluationEvidence {
            if (id == null
                    || tenantRef == null
                    || suiteHash == null
                    || suiteHash.isBlank()
                    || candidateFingerprint == null
                    || candidateFingerprint.isBlank()
                    || createdAt == null) {
                throw new IllegalArgumentException("评测证据字段不能为空");
            }
        }
    }

    /**
     * 保存一个经固定评测证据批准的模型与 Prompt 发布。
     */
    record ModelRelease(
            UUID id,
            TenantRef tenantRef,
            String candidateFingerprint,
            UUID evidenceId,
            int rolloutPercentage,
            boolean active,
            Instant createdAt
    ) {
        /**
         * 校验发布指纹、证据和灰度比例。
         */
        public ModelRelease {
            if (id == null
                    || tenantRef == null
                    || candidateFingerprint == null
                    || candidateFingerprint.isBlank()
                    || evidenceId == null
                    || createdAt == null
                    || rolloutPercentage < 0
                    || rolloutPercentage > 100) {
                throw new IllegalArgumentException("模型发布字段不合法");
            }
        }
    }
}
