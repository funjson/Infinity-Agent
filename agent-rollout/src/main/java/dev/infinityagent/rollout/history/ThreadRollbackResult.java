package dev.infinityagent.rollout.history;

/**
 * 描述回滚标记与模型可见历史投影已经原子提交后的结果。
 *
 * @param markerSequence 新增回滚标记的 canonical sequence
 * @param historyRevision 新的历史修订号
 * @param numTurns 回滚标记请求移除的用户轮次数
 */
public record ThreadRollbackResult(
        long markerSequence,
        long historyRevision,
        int numTurns
) {

    /** 校验提交后的序号、修订号和轮次数。 */
    public ThreadRollbackResult {
        if (markerSequence <= 0 || historyRevision <= 0 || numTurns <= 0) {
            throw new IllegalArgumentException("markerSequence 和 historyRevision 必须大于零");
        }
    }
}
