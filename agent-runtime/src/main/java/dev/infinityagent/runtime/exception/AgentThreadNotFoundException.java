package dev.infinityagent.runtime.exception;

import java.util.UUID;

/**
 * 表示 Runtime 操作引用的 Agent Thread 不存在。
 *
 * <p>会话存在性属于 Runtime 命令边界，而不是 HTTP 控制面的专属规则。控制面只负责
 * 把该稳定异常映射为 404；CLI、IDE 或其他宿主也可以复用相同语义。</p>
 */
public final class AgentThreadNotFoundException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final UUID threadId;

    /**
     * 创建缺失 Thread 异常。
     *
     * @param threadId 无法找到的 Thread 标识
     */
    public AgentThreadNotFoundException(UUID threadId) {
        super("Agent Thread not found: " + threadId);
        this.threadId = threadId;
    }

    /**
     * 返回无法找到的 Thread 标识。
     *
     * @return Thread 标识
     */
    public UUID threadId() {
        return threadId;
    }
}
