package dev.infinityagent.governance;

import dev.infinityagent.domain.tenant.TenantRef;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * 定义按租户、任务和用途签发短期最小权限凭证的端口。
 *
 * <p>实现不得把 secretValues 写入日志、数据库、审计或 Runtime Transcript；持久化层
 * 只能保存 leaseId、用途、过期时间和撤销状态。</p>
 */
public interface SecretBroker {
    /**
     * 为具体任务签发短期凭证租约。
     *
     * @param tenantRef 认证租户
     * @param taskId 绑定任务
     * @param purpose 受控用途
     * @param expiresAt 最晚过期时间
     * @return 内存中的短期租约
     */
    SecretLease issue(
            TenantRef tenantRef,
            UUID taskId,
            String purpose,
            Instant expiresAt
    );

    /**
     * 主动撤销租约。
     *
     * @param leaseId 租约标识
     */
    void revoke(UUID leaseId);

    /**
     * 保存只允许传给目标 Worker 的短期凭证。
     *
     * @param leaseId 租约标识
     * @param tenantRef 租户
     * @param taskId 任务
     * @param purpose 用途
     * @param secretValues 凭证键值，仅存在于内存
     * @param expiresAt 过期时间
     */
    record SecretLease(
            UUID leaseId,
            TenantRef tenantRef,
            UUID taskId,
            String purpose,
            Map<String, String> secretValues,
            Instant expiresAt
    ) implements AutoCloseable {
        /**
         * 校验短期凭证租约字段。
         */
        public SecretLease {
            if (leaseId == null
                    || tenantRef == null
                    || taskId == null
                    || purpose == null
                    || purpose.isBlank()
                    || secretValues == null
                    || expiresAt == null) {
                throw new IllegalArgumentException("Secret 租约字段不能为空");
            }
            secretValues = Map.copyOf(secretValues);
        }

        /**
         * 释放调用方持有的值引用；真正撤销仍由 Broker 完成。
         */
        @Override
        public void close() {
            // Record 不可变，调用方应使用 try-with-resources 缩短引用寿命；撤销由 Broker 显式执行。
        }
    }
}
