package dev.infinityagent.rollout.replay;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 保存某个 canonical sequence 处的可验证 Replay 投影。
 *
 * <p>检查点只用于加快加载。它必须能被丢弃并由完整 Rollout 重新生成，不能取代原始记录。</p>
 *
 * @param checkpointId 检查点标识
 * @param threadId Thread 标识
 * @param throughSequence 已包含的最后 sequence
 * @param projectionVersion 投影结构版本
 * @param state 纯 Replay 状态
 * @param projectionHash 状态摘要
 * @param createdAt 创建时间
 */
public record ReplayCheckpoint(
        UUID checkpointId,
        UUID threadId,
        long throughSequence,
        int projectionVersion,
        ReplayState state,
        String projectionHash,
        Instant createdAt
) {

    /** 校验检查点关联、版本和状态摘要。 */
    public ReplayCheckpoint {
        Objects.requireNonNull(checkpointId, "checkpointId 不能为空");
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(state, "state 不能为空");
        Objects.requireNonNull(projectionHash, "projectionHash 不能为空");
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
        if (throughSequence <= 0 || projectionVersion <= 0) {
            throw new IllegalArgumentException("检查点 sequence 和 projectionVersion 必须大于零");
        }
        if (!threadId.equals(state.threadId()) || throughSequence != state.lastSequence()) {
            throw new IllegalArgumentException("检查点与 ReplayState 关联不一致");
        }
        if (!projectionHash.equals(state.projectionHash())) {
            throw new IllegalArgumentException("检查点 projectionHash 校验失败");
        }
    }

    /** 根据当前 Replay 状态创建第一版投影检查点。 */
    public static ReplayCheckpoint fromState(ReplayState state, Instant createdAt) {
        Objects.requireNonNull(state, "state 不能为空");
        if (state.lastSequence() <= 0) {
            throw new IllegalArgumentException("空 ReplayState 不能创建检查点");
        }
        return new ReplayCheckpoint(
                UUID.randomUUID(),
                state.threadId(),
                state.lastSequence(),
                1,
                state,
                state.projectionHash(),
                createdAt
        );
    }
}
