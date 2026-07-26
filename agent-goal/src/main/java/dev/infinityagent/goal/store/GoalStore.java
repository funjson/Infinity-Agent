package dev.infinityagent.goal.store;

import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 定义 Thread Goal 的单一当前值和条件写入端口。
 *
 * <p>数据库实现必须让每个方法在单个事务中完成读取、条件判断和写入，不能在 Service
 * 先查后写后再假定 revision 未变化。已经成功提交的同一领域事实必须幂等返回首次结果；
 * 相同 eventId 或确定性状态键承载不同内容时必须失败关闭。</p>
 */
public interface GoalStore {

    /**
     * 查询 Thread 当前 Goal。
     *
     * @param threadId Thread 标识
     * @return 当前 Goal；尚未创建或已清除时为空
     */
    Optional<ThreadGoal> findByThreadId(UUID threadId);

    /**
     * 列出应用启动后允许 Continuation Coordinator 继续调度的 ACTIVE Goal。
     *
     * <p>该查询只返回目标控制面事实；是否已有活动 Task、是否具备运行配额以及如何恢复由
     * Runtime 再次裁决，Store 不通过关键词或目标正文推断意图。</p>
     *
     * @return 按实现定义的稳定顺序返回所有 ACTIVE Goal
     */
    List<ThreadGoal> listContinuableGoals();

    /**
     * 在不存在未完成 Goal 时创建目标；当前 Goal 已 COMPLETE 时允许原子替换。
     *
     * @param goal 新目标
     * @return 条件写入结果
     */
    GoalWriteResult createOrReplaceCompleted(ThreadGoal goal);

    /**
     * 使用 Goal 身份与修订号 CAS 更新状态。
     *
     * @param threadId Thread 标识
     * @param expectedFence 模型或控制面捕获的旧快照栅栏
     * @param newStatus 新状态
     * @param now 更新时间
     * @return 条件写入结果
     */
    GoalWriteResult updateStatus(
            UUID threadId,
            GoalRevisionFence expectedFence,
            GoalStatus newStatus,
            Instant now
    );

    /**
     * 使用 Goal 身份与 revision CAS 更新已有 Goal 的可选控制面字段。
     *
     * <p>省略字段保持不变；至少需要提供 objective、status 或 tokenBudget 之一。不存在 Goal
     * 时必须返回 NOT_FOUND，不能在 Store 内隐式创建。</p>
     *
     * @param threadId Thread 标识
     * @param expectedFence 控制面读取到的旧 Goal 栅栏
     * @param objective 可选的新目标正文
     * @param status 可选的新公开状态
     * @param tokenBudget 可选的新 Token 预算
     * @param now 更新发生时间
     * @return 条件写入结果
     */
    GoalWriteResult updateFromControlPlane(
            UUID threadId,
            GoalRevisionFence expectedFence,
            Optional<String> objective,
            Optional<GoalStatus> status,
            Optional<Long> tokenBudget,
            Instant now
    );

    /**
     * 对当前 Goal 原子累加使用量。
     *
     * <p>该操作只校验 goalId 而不要求旧 revision，从而允许同一目标的并发模型调用安全记账；
     * 但新的使用量事实只接受 ACTIVE 或 BUDGET_LIMITED Goal。暂停、阻塞、配额受限、完成或
     * 已被替换目标的晚到记账必须拒绝。</p>
     *
     * @param threadId Thread 标识
     * @param eventId 跨调用重试保持稳定的使用量事实标识
     * @param expectedGoalId 产生本次使用量的 Goal 标识
     * @param tokenDelta 新增 Token 数
     * @param timeDeltaSeconds 新增运行秒数
     * @param now 更新时间
     * @return 条件写入结果
     */
    GoalWriteResult addUsage(
            UUID threadId,
            UUID eventId,
            UUID expectedGoalId,
            long tokenDelta,
            long timeDeltaSeconds,
            Instant now
    );

    /**
     * 在终止性 Turn Error 后按采样时 goalId 原子停止活动 Goal。
     *
     * <p>BLOCKED 只允许覆盖 ACTIVE；USAGE_LIMITED 允许覆盖 ACTIVE 或 BUDGET_LIMITED。
     * eventId 必须幂等，且新的 Goal 身份绝不能被旧 Turn Error 覆盖。</p>
     *
     * @param threadId Thread 标识
     * @param eventId 稳定 Turn Error 事实标识
     * @param expectedGoalId 该 Turn 采样时绑定的 Goal 标识
     * @param newStatus BLOCKED 或 USAGE_LIMITED
     * @param now 更新时间
     * @return 条件写入结果
     */
    GoalWriteResult stopAfterTurnError(
            UUID threadId,
            UUID eventId,
            UUID expectedGoalId,
            GoalStatus newStatus,
            Instant now
    );

    /**
     * 使用 Goal 身份与修订号 CAS 清除当前 Goal。
     *
     * @param threadId Thread 标识
     * @param expectedFence 控制面捕获的旧快照栅栏
     * @param now 清除事实发生时间
     * @return 条件写入结果
     */
    GoalWriteResult clear(UUID threadId, GoalRevisionFence expectedFence, Instant now);
}
