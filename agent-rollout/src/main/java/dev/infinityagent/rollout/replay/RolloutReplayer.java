package dev.infinityagent.rollout.replay;

import dev.infinityagent.rollout.model.RolloutRecord;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 从 canonical Rollout 或“检查点 + tail”纯函数式重建会话历史投影。
 *
 * <p>Replay 不得执行模型、工具、网络调用或发布实时事件。未知 envelope 版本、sequence
 * 缺口、跨 Thread 记录和非法回滚边界一律失败关闭。</p>
 */
public final class RolloutReplayer {
    private final Set<Integer> supportedSchemaVersions;
    private final int supportedProjectionVersion;

    /** 创建仅支持明确版本集合的严格 Replay。 */
    public RolloutReplayer(
            Set<Integer> supportedSchemaVersions,
            int supportedProjectionVersion
    ) {
        this.supportedSchemaVersions = Set.copyOf(Objects.requireNonNull(
                supportedSchemaVersions,
                "supportedSchemaVersions 不能为空"
        ));
        if (this.supportedSchemaVersions.isEmpty()
                || this.supportedSchemaVersions.stream().anyMatch(version -> version <= 0)) {
            throw new IllegalArgumentException("必须配置至少一个正数 schemaVersion");
        }
        if (supportedProjectionVersion <= 0) {
            throw new IllegalArgumentException("supportedProjectionVersion 必须大于零");
        }
        this.supportedProjectionVersion = supportedProjectionVersion;
    }

    /** 创建只支持第一版 envelope 和投影的 Replay。 */
    public static RolloutReplayer strictVersionOne() {
        return new RolloutReplayer(Set.of(1), 1);
    }

    /** 从空状态重放完整 Rollout。 */
    public ReplayState replay(UUID threadId, List<RolloutRecord> records) {
        return replay(threadId, records, Optional.empty());
    }

    /**
     * 从可选检查点开始重放严格连续的 tail。
     *
     * @param threadId Thread 标识
     * @param records 检查点之后的连续记录；无检查点时为完整 Rollout
     * @param checkpoint 可选性能检查点
     * @return 重建后的不可变投影
     */
    public ReplayState replay(
            UUID threadId,
            List<RolloutRecord> records,
            Optional<ReplayCheckpoint> checkpoint
    ) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(records, "records 不能为空");
        Objects.requireNonNull(checkpoint, "checkpoint 不能为空");
        ReplayState state = checkpoint.map(value -> restoreCheckpoint(threadId, value))
                .orElseGet(() -> ReplayState.initial(threadId));
        for (RolloutRecord record : List.copyOf(records)) {
            if (!supportedSchemaVersions.contains(record.schemaVersion())) {
                throw new UnsupportedRolloutSchemaException(record.schemaVersion());
            }
            state = state.apply(record);
        }
        return state;
    }

    /** 校验检查点版本、Thread 和摘要后恢复 Replay 起点。 */
    private ReplayState restoreCheckpoint(UUID threadId, ReplayCheckpoint checkpoint) {
        if (checkpoint.projectionVersion() != supportedProjectionVersion) {
            throw new RolloutReplayException(
                    "不支持的 Replay projectionVersion: " + checkpoint.projectionVersion()
            );
        }
        if (!threadId.equals(checkpoint.threadId())) {
            throw new RolloutReplayException("Replay 检查点属于其他 Thread");
        }
        if (!checkpoint.projectionHash().equals(checkpoint.state().projectionHash())) {
            throw new RolloutReplayException("Replay 检查点摘要不一致");
        }
        return checkpoint.state();
    }
}
