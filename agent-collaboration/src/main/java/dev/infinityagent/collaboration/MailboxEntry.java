package dev.infinityagent.collaboration;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示跨代理持久化 Mailbox 中的一条有序通知。
 *
 * @param sequence 目标 Agent Mailbox 内严格递增序号
 * @param publicId 幂等公开标识
 * @param rootThreadId 根 Agent Thread
 * @param senderThreadId 发送方 Agent Thread
 * @param targetThreadId 接收方 Agent Thread
 * @param kind 消息类型
 * @param content 消息正文，仅进入目标 Agent 上下文，不写日志
 * @param createdAt 创建时间
 */
public record MailboxEntry(
        long sequence,
        UUID publicId,
        UUID rootThreadId,
        UUID senderThreadId,
        UUID targetThreadId,
        Kind kind,
        String content,
        Instant createdAt
) {
    /**
     * 定义普通消息、后续任务和完成通知三类 Mailbox 事实。
     */
    public enum Kind {
        /** 只排入 Mailbox，不主动启动空闲 Agent。 */
        MESSAGE,
        /** 空闲时启动新 Turn，活动时在安全点注入。 */
        FOLLOWUP,
        /** 子代理终态通知，不主动唤醒父代理。 */
        COMPLETION
    }

    /**
     * 校验 Mailbox 序号、关联身份、类型和正文。
     */
    public MailboxEntry {
        if (sequence < 0) {
            throw new IllegalArgumentException("Mailbox 序号不能为负数");
        }
        Objects.requireNonNull(publicId, "publicId 不能为空");
        Objects.requireNonNull(rootThreadId, "rootThreadId 不能为空");
        Objects.requireNonNull(senderThreadId, "senderThreadId 不能为空");
        Objects.requireNonNull(targetThreadId, "targetThreadId 不能为空");
        Objects.requireNonNull(kind, "kind 不能为空");
        content = Objects.requireNonNull(content, "content 不能为空");
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
    }
}
