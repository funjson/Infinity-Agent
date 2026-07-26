package dev.infinityagent.rollout.history;

import java.util.Objects;

/**
 * 提供与 Codex Thread Rollback 对齐的应用无关入口。
 *
 * <p>该服务不操作工作区，也不执行补偿动作；它只委托 Store 追加回滚事实并重建模型
 * 可见历史。事务、行锁和 MySQL 可见投影属于基础设施实现。</p>
 */
public final class ThreadHistoryService {
    private final ThreadRollbackStore rollbackStore;

    /** 创建历史服务。 */
    public ThreadHistoryService(ThreadRollbackStore rollbackStore) {
        this.rollbackStore = Objects.requireNonNull(rollbackStore, "rollbackStore 不能为空");
    }

    /** 追加回滚标记并返回新的历史修订。 */
    public ThreadRollbackResult rollback(ThreadRollbackCommand command) {
        return rollbackStore.rollback(Objects.requireNonNull(command, "command 不能为空"));
    }
}
