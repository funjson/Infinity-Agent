package dev.infinityagent.rollout.history;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 描述一次按用户轮次数回滚 Thread 模型可见历史的命令。
 *
 * @param threadId 目标 Thread
 * @param numTurns 从当前可见历史尾部移除的用户轮次数
 * @param expectedHeadSequence 调用方读取到的 canonical Rollout head
 * @param eventId 跨请求重试保持稳定的幂等事件标识
 * @param reasonCode 不包含用户正文的稳定原因码
 * @param createdAt 回滚事实发生时间
 */
public record ThreadRollbackCommand(
        UUID threadId,
        int numTurns,
        long expectedHeadSequence,
        UUID eventId,
        String reasonCode,
        Instant createdAt
) {

    /** 校验回滚数量、并发栅栏和幂等标识。 */
    public ThreadRollbackCommand {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(eventId, "eventId 不能为空");
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
        reasonCode = requireText(reasonCode);
        if (numTurns <= 0) {
            throw new IllegalArgumentException("numTurns 必须大于零");
        }
        if (expectedHeadSequence <= 0) {
            throw new IllegalArgumentException("expectedHeadSequence 必须大于零");
        }
    }

    /** 校验稳定原因码非空。 */
    private static String requireText(String value) {
        Objects.requireNonNull(value, "reasonCode 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("reasonCode 不能为空白");
        }
        return normalized;
    }
}
