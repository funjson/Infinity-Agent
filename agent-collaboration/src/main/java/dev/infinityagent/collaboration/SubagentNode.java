package dev.infinityagent.collaboration;

import dev.infinityagent.domain.workspace.WorkspaceRef;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 保存一个子代理在线程树中的稳定身份、父子关系和隔离工作区。
 *
 * @param threadId 子代理 Thread，同时作为公开 agent id
 * @param rootThreadId 根 Agent Thread
 * @param parentThreadId 直接父 Agent Thread
 * @param canonicalPath 以 {@code /root} 开始的规范任务路径
 * @param taskName 父代理分配的稳定任务名称
 * @param depth 相对根代理的深度
 * @param workspaceRef 独立可写工作区
 * @param status 当前生命周期状态
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 */
public record SubagentNode(
        UUID threadId,
        UUID rootThreadId,
        UUID parentThreadId,
        String canonicalPath,
        String taskName,
        int depth,
        WorkspaceRef workspaceRef,
        SubagentStatus status,
        Instant createdAt,
        Instant updatedAt
) {
    /**
     * 校验子代理身份、树路径、深度、工作区和生命周期时间。
     */
    public SubagentNode {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(rootThreadId, "rootThreadId 不能为空");
        Objects.requireNonNull(parentThreadId, "parentThreadId 不能为空");
        canonicalPath = requireText(canonicalPath, "canonicalPath");
        taskName = requireText(taskName, "taskName");
        Objects.requireNonNull(workspaceRef, "workspaceRef 不能为空");
        Objects.requireNonNull(status, "status 不能为空");
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
        Objects.requireNonNull(updatedAt, "updatedAt 不能为空");
        if (depth < 1 || !canonicalPath.startsWith("/root/")) {
            throw new IllegalArgumentException("子代理深度或规范路径不合法");
        }
    }

    /**
     * 返回生命周期状态更新后的不可变副本。
     *
     * @param target 目标状态
     * @param now 更新时间
     * @return 更新后的子代理
     */
    public SubagentNode withStatus(SubagentStatus target, Instant now) {
        return new SubagentNode(
                threadId,
                rootThreadId,
                parentThreadId,
                canonicalPath,
                taskName,
                depth,
                workspaceRef,
                target,
                createdAt,
                now
        );
    }

    /**
     * 校验文本字段非空并返回去除首尾空白后的值。
     */
    private static String requireText(String value, String field) {
        String normalized = Objects.requireNonNull(value, field + " 不能为空").strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
