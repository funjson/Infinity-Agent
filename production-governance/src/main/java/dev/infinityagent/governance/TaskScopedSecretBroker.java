package dev.infinityagent.governance;

import dev.infinityagent.domain.tenant.TenantRef;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按租户、任务、用途和过期时间签发短期 Secret 租约。
 *
 * <p>该 Broker 不保存 Secret 值，只保存可撤销租约元数据。真实值由部署环境的
 * SecretValueResolver 即时读取并直接交给目标 Worker；数据库和日志永远不可见。</p>
 */
public final class TaskScopedSecretBroker implements SecretBroker {
    private final SecretValueResolver resolver;
    private final Clock clock;
    private final Map<UUID, LeaseMetadata> active = new ConcurrentHashMap<>();

    /**
     * 创建任务绑定 Secret Broker。
     */
    public TaskScopedSecretBroker(SecretValueResolver resolver, Clock clock) {
        this.resolver = Objects.requireNonNull(resolver, "resolver 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
    }

    /**
     * 校验过期时间并即时解析最小权限值。
     */
    @Override
    public SecretLease issue(
            TenantRef tenantRef,
            UUID taskId,
            String purpose,
            Instant expiresAt
    ) {
        Objects.requireNonNull(tenantRef, "tenantRef 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        String normalizedPurpose = Objects.requireNonNull(purpose, "purpose 不能为空").strip();
        Objects.requireNonNull(expiresAt, "expiresAt 不能为空");
        if (normalizedPurpose.isEmpty() || !expiresAt.isAfter(clock.instant())) {
            throw new IllegalArgumentException("Secret 用途或过期时间不合法");
        }
        UUID leaseId = UUID.randomUUID();
        Map<String, String> values = Map.copyOf(
                resolver.resolve(tenantRef, taskId, normalizedPurpose)
        );
        active.put(
                leaseId,
                new LeaseMetadata(tenantRef, taskId, normalizedPurpose, expiresAt)
        );
        return new SecretLease(
                leaseId,
                tenantRef,
                taskId,
                normalizedPurpose,
                values,
                expiresAt
        );
    }

    /**
     * 撤销租约元数据；已发送给 Worker 的值必须由 Worker TTL 同时限制。
     */
    @Override
    public void revoke(UUID leaseId) {
        active.remove(Objects.requireNonNull(leaseId, "leaseId 不能为空"));
    }

    /**
     * 定义从 Vault、云 Secret Manager 或其他受信任来源即时读取值的端口。
     */
    @FunctionalInterface
    public interface SecretValueResolver {
        /**
         * 返回指定租户、任务和用途允许暴露的最小键值集合。
         */
        Map<String, String> resolve(TenantRef tenantRef, UUID taskId, String purpose);
    }

    /**
     * 保存不含 Secret 值的可撤销租约元数据。
     */
    private record LeaseMetadata(
            TenantRef tenantRef,
            UUID taskId,
            String purpose,
            Instant expiresAt
    ) {
        /**
         * 校验租约元数据。
         */
        private LeaseMetadata {
            if (tenantRef == null
                    || taskId == null
                    || purpose == null
                    || purpose.isBlank()
                    || expiresAt == null) {
                throw new IllegalArgumentException("Secret 租约元数据不能为空");
            }
        }
    }
}
