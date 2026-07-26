package dev.infinityagent.tools.execution.diff;

import java.util.Objects;
import java.util.UUID;

/**
 * 保存某个 Task/Turn 当前可查询的聚合文件差异。
 *
 * <p>{@link TurnDiffState#INVALIDATED} 时不会保留此前生成的差异文本，调用方必须明确展示
 * “本轮变化无法精确追踪”，而不是继续展示可能遗漏后续写入的旧结果。</p>
 *
 * @param taskId 执行本轮工作的 Task 标识
 * @param turnId 用户轮次标识
 * @param state 差异可信状态
 * @param unifiedDiff 精确聚合差异；空字符串表示没有可展示差异
 * @param appliedDeltaCount 已成功吸收的精确补丁批次数
 * @param invalidationReason 失效原因；仅失效状态存在
 */
public record TurnDiffSnapshot(
        UUID taskId,
        UUID turnId,
        TurnDiffState state,
        String unifiedDiff,
        int appliedDeltaCount,
        TurnDiffInvalidationReason invalidationReason
) {
    /**
     * 校验状态、差异文本和失效原因保持一致。
     */
    public TurnDiffSnapshot {
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(state, "state 不能为空");
        unifiedDiff = unifiedDiff == null ? "" : unifiedDiff;
        if (appliedDeltaCount < 0) {
            throw new IllegalArgumentException("appliedDeltaCount 不能小于零");
        }
        if (state == TurnDiffState.INVALIDATED) {
            Objects.requireNonNull(invalidationReason, "失效状态必须提供 invalidationReason");
            if (!unifiedDiff.isEmpty()) {
                throw new IllegalArgumentException("失效状态不能继续暴露旧差异");
            }
        } else if (invalidationReason != null) {
            throw new IllegalArgumentException("有效状态不能包含 invalidationReason");
        }
        if (state == TurnDiffState.EMPTY && !unifiedDiff.isEmpty()) {
            throw new IllegalArgumentException("空状态不能包含差异文本");
        }
        if (state == TurnDiffState.EXACT && unifiedDiff.isEmpty()) {
            throw new IllegalArgumentException("精确状态必须包含差异文本");
        }
    }

    /**
     * 判断当前是否能够向用户展示精确的本轮差异。
     *
     * @return 存在精确差异时返回 {@code true}
     */
    public boolean hasExactDiff() {
        return state == TurnDiffState.EXACT;
    }
}
