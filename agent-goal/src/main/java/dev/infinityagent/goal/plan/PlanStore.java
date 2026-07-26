package dev.infinityagent.goal.plan;

import java.util.Optional;
import java.util.UUID;

/**
 * 定义 Task 最近计划快照的查询和乐观锁替换端口。
 *
 * <p>语义完全相同的完整快照重试必须返回首次结果；相同 expected revision 的不同快照
 * 只能有一个成功。</p>
 */
public interface PlanStore {

    /**
     * 查询 Task 最近一次完整计划快照。
     *
     * @param taskId Task 标识
     * @return 当前计划；尚未调用 update_plan 时为空
     */
    Optional<TaskPlan> findByTaskId(UUID taskId);

    /**
     * 使用 expectedRevision 原子替换完整计划快照。
     *
     * <p>expectedRevision 为零表示只允许首次创建；大于零时必须与当前 revision 一致。</p>
     *
     * @param plan 待写入的完整计划
     * @param expectedRevision 调用方读取到的旧 revision，首次创建为零
     * @return 条件写入结果
     */
    PlanWriteResult replace(TaskPlan plan, long expectedRevision);
}
