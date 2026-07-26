package dev.infinityagent.logging;

import java.util.Objects;
import java.util.UUID;

/**
 * 保存日志 MDC 使用的 Agent 关联标识。
 */
public record AgentLogContext(
        String traceId,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        UUID stepId,
        String toolCallId
) {

    /**
     * 创建不携带业务标识的空日志上下文。
     *
     * @return 空日志上下文
     */
    public static AgentLogContext empty() {
        return new AgentLogContext(null, null, null, null, null, null);
    }

    /**
     * 创建只携带 Thread 标识的日志上下文。
     *
     * @param threadId Agent 会话标识
     * @return Thread 级日志上下文
     */
    public static AgentLogContext thread(UUID threadId) {
        return new AgentLogContext(
                null,
                Objects.requireNonNull(threadId, "threadId 不能为空"),
                null,
                null,
                null,
                null
        );
    }

    /**
     * 创建任务级日志上下文。
     *
     * @param threadId Agent 会话标识
     * @param turnId Agent 轮次标识
     * @param taskId Agent 任务标识
     * @return 任务级日志上下文
     */
    public static AgentLogContext task(UUID threadId, UUID turnId, UUID taskId) {
        return new AgentLogContext(null, threadId, turnId, taskId, null, null);
    }

    /**
     * 创建仅包含任务标识的日志上下文。
     *
     * <p>该方法用于调度或持久化层只掌握任务标识的场景，避免为了写日志再次查询
     * Thread 与 Turn，从而扩大事务范围或引入额外竞争。</p>
     *
     * @param taskId Agent 任务标识
     * @return 仅包含任务标识的日志上下文
     */
    public static AgentLogContext taskOnly(UUID taskId) {
        return new AgentLogContext(null, null, null, taskId, null, null);
    }

    /**
     * 在当前上下文中补充步骤标识。
     *
     * @param newStepId 步骤标识
     * @return 新的不可变日志上下文
     */
    public AgentLogContext withStep(UUID newStepId) {
        return new AgentLogContext(traceId, threadId, turnId, taskId, newStepId, toolCallId);
    }

    /**
     * 在当前上下文中补充工具调用标识。
     *
     * @param newToolCallId 工具调用标识
     * @return 新的不可变日志上下文
     */
    public AgentLogContext withToolCall(String newToolCallId) {
        return new AgentLogContext(traceId, threadId, turnId, taskId, stepId, newToolCallId);
    }

    /**
     * 在当前上下文中补充链路追踪标识。
     *
     * @param newTraceId 链路追踪标识
     * @return 新的不可变日志上下文
     */
    public AgentLogContext withTrace(String newTraceId) {
        return new AgentLogContext(
                Objects.requireNonNull(newTraceId, "newTraceId 不能为空"),
                threadId,
                turnId,
                taskId,
                stepId,
                toolCallId
        );
    }
}
