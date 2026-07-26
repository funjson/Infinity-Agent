package dev.infinityagent.governance;

import dev.infinityagent.domain.tenant.TenantRef;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示不含 Prompt、工具原始参数、输出或凭证的安全审计事实。
 *
 * @param publicId 幂等标识
 * @param tenantRef 租户
 * @param threadId 可选 Thread
 * @param taskId 可选 Task
 * @param toolCallId 可选工具调用标识
 * @param eventType 稳定事件类型
 * @param attributes 安全元数据
 * @param createdAt 创建时间
 */
public record GovernanceAudit(
        UUID publicId,
        TenantRef tenantRef,
        UUID threadId,
        UUID taskId,
        String toolCallId,
        String eventType,
        Map<String, String> attributes,
        Instant createdAt
) {
    /**
     * 校验审计身份、事件类型、属性和时间。
     */
    public GovernanceAudit {
        Objects.requireNonNull(publicId, "publicId 不能为空");
        Objects.requireNonNull(tenantRef, "tenantRef 不能为空");
        eventType = Objects.requireNonNull(eventType, "eventType 不能为空").strip();
        attributes = Map.copyOf(Objects.requireNonNull(attributes, "attributes 不能为空"));
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
        if (eventType.isEmpty()) {
            throw new IllegalArgumentException("审计事件类型不能为空白");
        }
    }
}
