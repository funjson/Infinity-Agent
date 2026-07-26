package dev.infinityagent.policy.approval;

import java.util.Optional;
import java.util.UUID;

/**
 * 定义待审批请求的持久化端口。
 *
 * <p>数据库实现必须把请求创建与 Task、Turn、Thread 进入
 * {@code WAITING_APPROVAL} 放在同一事务中；该跨表事务由 Runtime Store 适配层完成。</p>
 */
public interface ApprovalRequestPort {
    /**
     * 幂等保存待审批请求；相同 ID 但绑定事实不同必须拒绝。
     *
     * @param request 尚未派发工具的审批请求
     * @return 数据库中的最终请求
     */
    ApprovalRequest savePending(ApprovalRequest request);

    /**
     * 按请求标识查询审批事实。
     *
     * @param requestId 审批请求标识
     * @return 存在时返回持久化请求
     */
    Optional<ApprovalRequest> findById(UUID requestId);
}
