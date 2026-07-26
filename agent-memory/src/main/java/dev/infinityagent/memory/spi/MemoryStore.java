package dev.infinityagent.memory.spi;

import dev.infinityagent.memory.model.MemoryCandidate;
import dev.infinityagent.memory.model.MemoryConsolidation;
import dev.infinityagent.memory.model.MemoryDocument;
import dev.infinityagent.memory.model.MemoryExtraction;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 定义阶段一候选租约、阶段二全局租约和活动记忆投影的持久化边界。
 */
public interface MemoryStore {
    /** 幂等登记一个成功完成的根 Task。 */
    void enqueue(UUID candidateId, UUID threadId, UUID taskId, Instant now);

    /** 认领一批可执行或租约已失效的阶段一候选。 */
    List<MemoryCandidate> claimCandidates(
            String owner,
            Instant now,
            Instant leaseExpiresAt,
            int limit
    );

    /** 以 lease owner 为 fence 完成阶段一提取。 */
    boolean completeExtraction(
            UUID candidateId,
            String owner,
            MemoryExtraction extraction,
            Instant now
    );

    /** 以 lease owner 为 fence 记录无输出或失败。 */
    boolean completeWithoutOutput(
            UUID candidateId,
            String owner,
            boolean retryable,
            int maximumAttempts,
            Instant now
    );

    /** 尝试获取全局唯一阶段二整合租约。 */
    boolean tryAcquireConsolidationLease(String owner, Instant now, Instant leaseExpiresAt);

    /** 返回尚未被阶段二消费的提取结果。 */
    List<MemoryCandidate> listExtracted(int limit);

    /** 返回当前活动及过期文档，供全局整合判断冲突和淘汰。 */
    List<MemoryDocument> listDocuments();

    /** 在全局 lease fence 下原子安装整合结果并消费候选。 */
    boolean installConsolidation(
            String owner,
            List<UUID> candidateIds,
            MemoryConsolidation consolidation,
            Instant now
    );

    /** 释放失败的阶段二租约，保留候选等待下次整合。 */
    void releaseConsolidationLease(String owner, Instant now);

    /** 返回紧凑记忆路由摘要；无活动记忆时为空。 */
    String memorySummary();

    /** 使用稳定文本匹配搜索活动记忆。 */
    List<MemoryDocument> search(String query, int limit);

    /** 按标识读取活动或 STALE 记忆。 */
    Optional<MemoryDocument> find(UUID memoryId);
}
