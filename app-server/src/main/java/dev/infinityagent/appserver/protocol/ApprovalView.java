package dev.infinityagent.appserver.protocol;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示服务端主动发送给客户端的安全审批摘要。
 *
 * @param requestId 审批请求标识
 * @param threadId Thread 标识
 * @param turnId Turn 标识
 * @param taskId Task 标识
 * @param taskAttempt Task 执行代次
 * @param toolName 工具名称
 * @param summary 用户可见摘要
 * @param suggestedScope 建议授权范围
 * @param permissions 精确权限摘要
 * @param createdAt 创建时间
 */
public record ApprovalView(
        UUID requestId,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        int taskAttempt,
        String toolName,
        String summary,
        String suggestedScope,
        List<PermissionView> permissions,
        Instant createdAt
) {
    /** 固化审批权限列表并校验关联字段。 */
    public ApprovalView {
        Objects.requireNonNull(requestId, "requestId 不能为空");
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(toolName, "toolName 不能为空");
        Objects.requireNonNull(summary, "summary 不能为空");
        Objects.requireNonNull(suggestedScope, "suggestedScope 不能为空");
        permissions = List.copyOf(Objects.requireNonNull(permissions, "permissions 不能为空"));
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
        if (taskAttempt < 1) {
            throw new IllegalArgumentException("taskAttempt 必须为正数");
        }
    }
}
