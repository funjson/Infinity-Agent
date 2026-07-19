package dev.infinityagent.runtime.store;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示创建 Active Turn 时，Thread 的唯一活动任务槽位已经被另一任务占用。
 *
 * <p>该异常是存储端口的显式并发裁决，不是数据库异常文本的包装。Submission Loop
 * 只能捕获这一类型并重读活动任务，将竞争失败的 fresh input 尝试转换为 Steer；约束损坏、
 * 连接失败和其他持久化异常必须继续失败，不能被误判为正常并发。</p>
 */
public final class ActiveTaskConflictException extends IllegalStateException {
    /** 保持异常在跨进程日志或测试序列化场景中的稳定类型版本。 */
    private static final long serialVersionUID = 1L;

    private final UUID threadId;
    private final UUID activeTaskId;

    /**
     * 创建包含冲突 Thread 与胜出任务标识的并发裁决。
     *
     * @param threadId 发生 Active Turn 竞争的会话标识
     * @param activeTaskId 已占用活动槽位的任务标识
     */
    public ActiveTaskConflictException(UUID threadId, UUID activeTaskId) {
        super("Thread 活动任务槽位已被占用：" + threadId);
        this.threadId = Objects.requireNonNull(threadId, "threadId 不能为空");
        this.activeTaskId = Objects.requireNonNull(
                activeTaskId,
                "activeTaskId 不能为空"
        );
    }

    /** 返回发生竞争的会话标识。 */
    public UUID threadId() {
        return threadId;
    }

    /** 返回已经占用活动槽位的任务标识。 */
    public UUID activeTaskId() {
        return activeTaskId;
    }
}
