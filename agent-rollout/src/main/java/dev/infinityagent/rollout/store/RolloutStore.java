package dev.infinityagent.rollout.store;

import dev.infinityagent.rollout.model.RolloutAppendBatch;
import dev.infinityagent.rollout.model.RolloutAppendResult;
import dev.infinityagent.rollout.model.RolloutPage;
import dev.infinityagent.rollout.replay.ReplayCheckpoint;

import java.util.Optional;
import java.util.UUID;

/**
 * 定义 canonical Rollout 的持久化端口。
 *
 * <p>实现必须在 Thread 行或等价线性化边界内校验 expected head、分配连续 sequence 并
 * 提交整个批次。重复 eventId 只有在全部内容完全一致时才允许返回既有事实；内容不同
 * 必须失败关闭。Runtime 领域投影、客户端 Item 和 Outbox 需要由基础设施在同一事务提交。</p>
 */
public interface RolloutStore {

    /**
     * 原子追加一个连续的普通记录批次。
     *
     * <p>该通用入口不得接受 {@code ROLLBACK_MARKER}。回滚还需要原子更新模型可见历史、
     * 客户端 Item 和 Outbox，只能经由 {@code ThreadRollbackStore} 的专用事务执行。</p>
     */
    RolloutAppendResult append(RolloutAppendBatch batch);

    /**
     * 从排他游标之后读取不超过 limit 条记录。
     *
     * <p>返回页必须先捕获稳定 head，且任何记录 sequence 都不得超过该 head；
     * {@code hasMore} 只相对于同一页返回的 head 计算。</p>
     */
    RolloutPage readAfter(UUID threadId, long afterExclusive, int limit);

    /** 返回指定 Thread 当前已经提交的 head sequence；空历史为零。 */
    long headSequence(UUID threadId);

    /** 读取不超过指定 Rollout head 的最近有效 Replay 检查点。 */
    Optional<ReplayCheckpoint> loadLatestCheckpoint(UUID threadId, long atOrBeforeSequence);

    /**
     * 幂等保存由纯 Replay 结果生成的检查点。
     *
     * <p>检查点是性能优化，不能替代或删除 canonical Rollout。</p>
     */
    void saveCheckpoint(ReplayCheckpoint checkpoint);
}
