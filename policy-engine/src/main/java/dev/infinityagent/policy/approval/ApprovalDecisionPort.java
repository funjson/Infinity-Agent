package dev.infinityagent.policy.approval;

import java.util.Optional;
import java.util.UUID;

/**
 * 定义审批决定的原子、幂等持久化端口。
 */
public interface ApprovalDecisionPort {
    /**
     * 将 PENDING 请求原子转换为决定状态。
     *
     * <p>实现必须检查请求对应的 Task Attempt 仍然有效，防止旧租约拥有者
     * 在恢复竞争中重新启动已失效任务。</p>
     *
     * @param decision 待应用的审批决定
     * @param expectedTaskAttempt 调用方期望的任务执行代次
     * @return 幂等写入结果
     */
    ApprovalDecisionResult decide(ApprovalDecision decision, int expectedTaskAttempt);

    /**
     * 查询某审批请求已经生效的决定。
     *
     * @param requestId 审批请求标识
     * @return 已决定时返回最终事实
     */
    Optional<ApprovalDecision> findByRequestId(UUID requestId);
}
