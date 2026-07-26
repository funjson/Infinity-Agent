package dev.infinityagent.controlplane.stream;

import java.util.UUID;

/**
 * 接收某个 Thread 已经提交新客户端 Item 的本地唤醒信号。
 *
 * <p>信号只降低投递延迟，不是事实来源。实现必须始终从持久化 sequence 恢复，允许重复和丢失。</p>
 */
@FunctionalInterface
public interface ThreadEventSignal {
    /** 唤醒订阅目标 Thread 的本地连接。 */
    void signal(UUID threadId);
}
