package dev.infinityagent.rollout.model;

import java.util.Objects;

/**
 * 描述一次追加式上下文回滚标记。
 *
 * <p>该载荷对齐 Codex 公开的 {@code ThreadRolledBack(num_turns)} 语义：回滚只改变后续
 * 模型可见历史，不删除原始 Rollout，也不撤销工作区、工具或外部系统副作用。历史修订号
 * 是 Infinity 为 MySQL 投影和跨进程并发控制增加的工程适配。</p>
 *
 * @param numTurns 从当前可见历史尾部移除的用户轮次数
 * @param previousHistoryRevision 回滚前历史修订号
 * @param newHistoryRevision 回滚后历史修订号
 * @param reasonCode 不包含用户正文的稳定原因码
 */
public record RollbackMarkerPayload(
        int numTurns,
        long previousHistoryRevision,
        long newHistoryRevision,
        String reasonCode
) implements RolloutPayload {

    /** 校验回滚边界和历史修订号必须形成连续迁移。 */
    public RollbackMarkerPayload {
        reasonCode = requireText(reasonCode);
        if (numTurns <= 0) {
            throw new IllegalArgumentException("numTurns 必须大于零");
        }
        if (previousHistoryRevision < 0) {
            throw new IllegalArgumentException("previousHistoryRevision 不能为负数");
        }
        if (newHistoryRevision != previousHistoryRevision + 1) {
            throw new IllegalArgumentException("newHistoryRevision 必须连续递增");
        }
    }

    /** 返回回滚载荷类型。 */
    @Override
    public String payloadType() {
        return "thread.rollback";
    }

    /** 返回回滚载荷版本。 */
    @Override
    public int payloadVersion() {
        return 1;
    }

    /** 返回参与 Replay 指纹计算的稳定表示。 */
    @Override
    public String canonicalForm() {
        return payloadType() + '\n' + payloadVersion() + '\n'
                + numTurns + '\n' + previousHistoryRevision + '\n'
                + newHistoryRevision + '\n' + reasonCode;
    }

    /** 校验原因码非空并去除首尾空白。 */
    private static String requireText(String value) {
        Objects.requireNonNull(value, "reasonCode 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("reasonCode 不能为空白");
        }
        return normalized;
    }
}
