package dev.infinityagent.domain.thread;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 表示可持续接收多个用户轮次的 Agent 会话，并维护会话级状态和版本号。
 */
public record AgentThread(
        UUID id,
        TenantRef tenantRef,
        ModelRef modelRef,
        WorkspaceRef workspaceRef,
        ThreadStatus status,
        long version,
        Instant createdAt,
        Instant updatedAt
) {
    private static final Set<ThreadStatus> FROM_CREATED = Set.of(
            ThreadStatus.RUNNING,
            ThreadStatus.RECOVERING,
            ThreadStatus.CANCELLED,
            ThreadStatus.ARCHIVED
    );
    private static final Set<ThreadStatus> FROM_IDLE = Set.of(
            ThreadStatus.RUNNING,
            ThreadStatus.RECOVERING,
            ThreadStatus.CANCELLED,
            ThreadStatus.ARCHIVED
    );
    private static final Set<ThreadStatus> FROM_RUNNING = Set.of(
            ThreadStatus.IDLE,
            ThreadStatus.WAITING_APPROVAL,
            ThreadStatus.RECOVERING,
            ThreadStatus.FAILED,
            ThreadStatus.CANCELLED
    );
    private static final Set<ThreadStatus> FROM_WAITING = Set.of(
            ThreadStatus.RUNNING,
            ThreadStatus.RECOVERING,
            ThreadStatus.FAILED,
            ThreadStatus.CANCELLED
    );
    private static final Set<ThreadStatus> FROM_RECOVERING = Set.of(
            ThreadStatus.RUNNING,
            ThreadStatus.IDLE,
            ThreadStatus.WAITING_APPROVAL,
            ThreadStatus.FAILED,
            ThreadStatus.CANCELLED
    );
    private static final Set<ThreadStatus> FROM_FAILED = Set.of(
            ThreadStatus.RUNNING,
            ThreadStatus.RECOVERING,
            ThreadStatus.IDLE,
            ThreadStatus.CANCELLED,
            ThreadStatus.ARCHIVED
    );

    /**
     * 校验会话标识、模型引用、生命周期状态、版本号和时间字段。
     */
    public AgentThread {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(tenantRef, "tenantRef 不能为空");
        Objects.requireNonNull(modelRef, "modelRef must not be null");
        Objects.requireNonNull(workspaceRef, "workspaceRef must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (version < 0) {
            throw new IllegalArgumentException("version must be non-negative");
        }
    }
    /**
     * 创建新的领域对象并持久化其初始状态。
     */
    public static AgentThread create(UUID id, ModelRef modelRef, Instant now) {
        return create(id, TenantRef.defaultRef(), modelRef, WorkspaceRef.defaultRef(), now);
    }

    /**
     * 创建绑定指定工作区的新 Agent Thread。
     *
     * @param id 会话标识
     * @param modelRef 模型引用
     * @param workspaceRef 工作区引用
     * @param now 创建时间
     * @return 新建会话
     */
    public static AgentThread create(
            UUID id,
            ModelRef modelRef,
            WorkspaceRef workspaceRef,
            Instant now
    ) {
        return create(id, TenantRef.defaultRef(), modelRef, workspaceRef, now);
    }

    /**
     * 创建绑定租户、模型和工作区的新 Agent Thread。
     *
     * @param id 会话标识
     * @param tenantRef 认证租户边界
     * @param modelRef 模型引用
     * @param workspaceRef 工作区引用
     * @param now 创建时间
     * @return 新建会话
     */
    public static AgentThread create(
            UUID id,
            TenantRef tenantRef,
            ModelRef modelRef,
            WorkspaceRef workspaceRef,
            Instant now
    ) {
        return new AgentThread(
                id,
                tenantRef,
                modelRef,
                workspaceRef,
                ThreadStatus.CREATED,
                0,
                now,
                now
        );
    }
    /**
     * 校验状态迁移并返回更新后的 Thread 副本。
     */
    public AgentThread transitionTo(ThreadStatus target, Instant now) {
        Objects.requireNonNull(target, "target must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (status == target) {
            return this;
        }
        if (!allowedTargets(status).contains(target)) {
            throw new IllegalStateException("Illegal thread transition: " + status + " -> " + target);
        }
        return new AgentThread(
                id,
                tenantRef,
                modelRef,
                workspaceRef,
                target,
                version + 1,
                createdAt,
                now
        );
    }

    /**
     * 返回指定会话状态允许迁移到的目标状态集合。
     */
    private static Set<ThreadStatus> allowedTargets(ThreadStatus source) {
        return switch (source) {
            case CREATED -> FROM_CREATED;
            case IDLE -> FROM_IDLE;
            case RUNNING -> FROM_RUNNING;
            case WAITING_APPROVAL -> FROM_WAITING;
            case RECOVERING -> FROM_RECOVERING;
            case FAILED -> FROM_FAILED;
            case CANCELLED, ARCHIVED -> Set.of();
        };
    }
}
