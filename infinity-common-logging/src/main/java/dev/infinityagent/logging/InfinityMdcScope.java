package dev.infinityagent.logging;

import org.slf4j.MDC;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 临时写入并恢复 MDC 的作用域对象。
 *
 * <p>该对象用于防止虚拟线程或线程池复用时发生日志上下文串线。调用方必须通过
 * try-with-resources 使用，确保无论正常返回还是异常退出都能够恢复原有 MDC。</p>
 */
final class InfinityMdcScope implements AutoCloseable {
    /** 链路追踪标识对应的 MDC 键。 */
    private static final String TRACE_ID = "traceId";
    /** Agent Thread 标识对应的 MDC 键。 */
    private static final String THREAD_ID = "agentThreadId";
    /** Agent Turn 标识对应的 MDC 键。 */
    private static final String TURN_ID = "turnId";
    /** Agent Task 标识对应的 MDC 键。 */
    private static final String TASK_ID = "taskId";
    /** Agent Step 标识对应的 MDC 键。 */
    private static final String STEP_ID = "stepId";
    /** 工具调用标识对应的 MDC 键。 */
    private static final String TOOL_CALL_ID = "toolCallId";

    /** 进入当前作用域前的 MDC 值，用于关闭时恢复。 */
    private final Map<String, String> previousValues;

    /**
     * 保存当前线程进入作用域前的 MDC 快照。
     *
     * @param previousValues 原有 MDC 值
     */
    private InfinityMdcScope(Map<String, String> previousValues) {
        this.previousValues = previousValues;
    }

    /**
     * 根据 Agent 日志上下文打开 MDC 作用域。
     *
     * @param context Agent 日志上下文
     * @return 可自动关闭的 MDC 作用域
     */
    static InfinityMdcScope open(AgentLogContext context) {
        Map<String, String> previous = new LinkedHashMap<>();
        put(previous, TRACE_ID, context.traceId());
        put(previous, THREAD_ID, value(context.threadId()));
        put(previous, TURN_ID, value(context.turnId()));
        put(previous, TASK_ID, value(context.taskId()));
        put(previous, STEP_ID, value(context.stepId()));
        put(previous, TOOL_CALL_ID, context.toolCallId());
        return new InfinityMdcScope(previous);
    }

    /**
     * 恢复进入作用域之前的 MDC 值。
     */
    @Override
    public void close() {
        previousValues.forEach((key, value) -> {
            if (value == null) {
                MDC.remove(key);
            } else {
                MDC.put(key, value);
            }
        });
    }

    /**
     * 保存旧值并写入新的 MDC 值；空值表示当前作用域应移除该键。
     *
     * @param previous 旧值快照
     * @param key MDC 键
     * @param value 新值
     */
    private static void put(Map<String, String> previous, String key, String value) {
        previous.put(key, MDC.get(key));
        if (value == null || value.isBlank()) {
            MDC.remove(key);
        } else {
            MDC.put(key, value);
        }
    }

    /**
     * 把可空关联标识转换为 MDC 字符串。
     *
     * @param value 可空标识
     * @return 字符串形式或 {@code null}
     */
    private static String value(Object value) {
        return value == null ? null : value.toString();
    }
}
