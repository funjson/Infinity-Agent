package dev.infinityagent.rollout.history;

/**
 * 定义回滚标记与模型可见历史投影的原子持久化端口。
 *
 * <p>实现必须在同一事务中拒绝活动 Turn、校验 Rollout head、追加 marker 并更新可见
 * Transcript。回滚不能删除审计记录，也不能撤销工具或工作区副作用。</p>
 */
@FunctionalInterface
public interface ThreadRollbackStore {

    /** 原子提交一次按用户轮次计数的 Thread 回滚。 */
    ThreadRollbackResult rollback(ThreadRollbackCommand command);
}
