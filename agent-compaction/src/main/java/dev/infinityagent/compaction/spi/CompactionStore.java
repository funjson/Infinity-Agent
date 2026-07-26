package dev.infinityagent.compaction.spi;

import dev.infinityagent.compaction.model.CompactionRecord;

import java.util.Optional;
import java.util.UUID;

/**
 * 定义压缩记录查询和 Replacement History 原子安装边界。
 */
public interface CompactionStore {
    /**
     * 原子安装压缩结果。
     *
     * <p>实现必须校验 Task attempt、当前模型可见 head 和旧历史可见性。竞争失败时不得
     * 隐藏任何旧 Transcript。</p>
     *
     * @param record 待安装压缩事实
     * @return 成功安装或已经存在完全相同事实时返回 {@code true}
     */
    boolean install(CompactionRecord record);

    /**
     * 查询 Thread 当前最新已安装压缩事实。
     *
     * @param threadId Thread 标识
     * @return 最新压缩；尚未压缩时为空
     */
    Optional<CompactionRecord> findLatest(UUID threadId);
}
