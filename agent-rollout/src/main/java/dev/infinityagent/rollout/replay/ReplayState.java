package dev.infinityagent.rollout.replay;

import dev.infinityagent.rollout.model.RollbackMarkerPayload;
import dev.infinityagent.rollout.model.RolloutRecord;
import dev.infinityagent.rollout.model.RolloutRecordType;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 表示纯 Replay 得到的 Thread 历史投影。
 *
 * <p>{@code auditRecords} 保留包括回滚标记在内的全部事实；{@code visibleRecords}
 * 表示当前历史修订下可供后续投影器使用的记录。该对象不执行模型、工具、网络或事件
 * 发布，因而可以安全地从空历史或检查点重复构造。</p>
 */
public final class ReplayState {
    private final UUID threadId;
    private final long lastSequence;
    private final long historyRevision;
    private final boolean sessionMetaSeen;
    private final List<RolloutRecord> visibleRecords;
    private final List<RolloutRecord> auditRecords;

    /** 创建不可变 Replay 状态。 */
    private ReplayState(
            UUID threadId,
            long lastSequence,
            long historyRevision,
            boolean sessionMetaSeen,
            List<RolloutRecord> visibleRecords,
            List<RolloutRecord> auditRecords
    ) {
        this.threadId = Objects.requireNonNull(threadId, "threadId 不能为空");
        this.lastSequence = lastSequence;
        this.historyRevision = historyRevision;
        this.sessionMetaSeen = sessionMetaSeen;
        this.visibleRecords = List.copyOf(visibleRecords);
        this.auditRecords = List.copyOf(auditRecords);
    }

    /** 创建尚未读取任何 Rollout 记录的初始状态。 */
    public static ReplayState initial(UUID threadId) {
        return new ReplayState(threadId, 0, 0, false, List.of(), List.of());
    }

    /** 返回 Thread 标识。 */
    public UUID threadId() {
        return threadId;
    }

    /** 返回最后已重放的 canonical sequence。 */
    public long lastSequence() {
        return lastSequence;
    }

    /** 返回当前模型可见历史修订号。 */
    public long historyRevision() {
        return historyRevision;
    }

    /** 返回是否已经观察到会话元数据。 */
    public boolean sessionMetaSeen() {
        return sessionMetaSeen;
    }

    /** 返回当前修订下仍然可见的记录。 */
    public List<RolloutRecord> visibleRecords() {
        return visibleRecords;
    }

    /** 返回自当前检查点以来重放的完整审计记录。 */
    public List<RolloutRecord> auditRecords() {
        return auditRecords;
    }

    /**
     * 应用一条严格相邻的 Rollout 记录并返回新状态。
     *
     * <p>回滚只裁剪 visible projection，原记录和回滚标记仍进入 audit trail。</p>
     */
    ReplayState apply(RolloutRecord record) {
        Objects.requireNonNull(record, "record 不能为空");
        if (!threadId.equals(record.threadId())) {
            throw new RolloutReplayException("Rollout 记录属于其他 Thread");
        }
        if (record.threadSequence() != lastSequence + 1) {
            throw new RolloutReplayException(
                    "Rollout sequence 不连续，期望 " + (lastSequence + 1)
                            + "，实际 " + record.threadSequence()
            );
        }
        if (lastSequence == 0 && record.recordType() != RolloutRecordType.SESSION_META) {
            throw new RolloutReplayException("Rollout 第一条记录必须是 SESSION_META");
        }

        List<RolloutRecord> nextVisible = new ArrayList<>(visibleRecords);
        List<RolloutRecord> nextAudit = new ArrayList<>(auditRecords);
        nextAudit.add(record);
        long nextRevision = historyRevision;
        if (record.recordType() == RolloutRecordType.ROLLBACK_MARKER) {
            RollbackMarkerPayload marker = (RollbackMarkerPayload) record.payload();
            if (marker.previousHistoryRevision() != historyRevision) {
                throw new RolloutReplayException("回滚标记的 previousHistoryRevision 与当前状态不一致");
            }
            // Codex 的 rollback 以用户轮次为边界，而不是按 Rollout 条目数裁剪。
            // 当前 Infinity 尚无 InterAgentCommunication 记录，因此只把持久化 USER
            // Transcript 识别为用户轮次；后续加入 Subagent 时必须扩展同一个边界判定。
            Set<UUID> turnsToRemove = newestUserTurns(nextVisible, marker.numTurns());
            nextVisible.removeIf(existing -> existing.turnId() != null
                    && turnsToRemove.contains(existing.turnId()));
            nextRevision = marker.newHistoryRevision();
        } else {
            nextVisible.add(record);
        }
        return new ReplayState(
                threadId,
                record.threadSequence(),
                nextRevision,
                sessionMetaSeen || record.recordType() == RolloutRecordType.SESSION_META,
                nextVisible,
                nextAudit
        );
    }

    /**
     * 从当前可见记录尾部识别需要移除的用户轮次。
     *
     * <p>当请求数量超过现有用户轮次时，与 Codex 一样移除全部可识别用户轮次；会话元数据
     * 等非 Turn 记录仍然保留。</p>
     */
    private static Set<UUID> newestUserTurns(List<RolloutRecord> records, int numTurns) {
        LinkedHashSet<UUID> turns = new LinkedHashSet<>();
        for (int index = records.size() - 1; index >= 0 && turns.size() < numTurns; index--) {
            RolloutRecord candidate = records.get(index);
            if (isUserTurnBoundary(candidate)) {
                turns.add(candidate.turnId());
            }
        }
        return Set.copyOf(turns);
    }

    /** 判断记录是否为当前 Rollout 版本中的真实用户消息边界。 */
    private static boolean isUserTurnBoundary(RolloutRecord record) {
        return record.turnId() != null
                && record.recordType() == RolloutRecordType.RESPONSE_ITEM
                && record.payload() instanceof dev.infinityagent.rollout.model.StableRolloutPayload payload
                && "transcript.user".equals(payload.payloadType());
    }

    /**
     * 返回当前 Replay 状态的稳定 SHA-256。
     *
     * <p>摘要同时覆盖模型可见投影和完整审计前缀。否则，某条已经被回滚隐藏的记录即使
     * 在检查点中被篡改，也可能因为可见投影未变化而逃过完整性校验。</p>
     */
    public String projectionHash() {
        StringBuilder canonical = new StringBuilder()
                .append(threadId).append('\n')
                .append(lastSequence).append('\n')
                .append(historyRevision).append('\n')
                .append(sessionMetaSeen).append("\n--visible--\n");
        for (RolloutRecord record : visibleRecords) {
            canonical.append(record.canonicalForm()).append("\n--record--\n");
        }
        canonical.append("--audit--\n");
        for (RolloutRecord record : auditRecords) {
            canonical.append(record.canonicalForm()).append("\n--record--\n");
        }
        return sha256(canonical.toString());
    }

    /** 使用 JDK SHA-256 计算检查点投影摘要。 */
    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", impossible);
        }
    }
}
