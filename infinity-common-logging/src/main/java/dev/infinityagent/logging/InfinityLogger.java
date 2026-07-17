package dev.infinityagent.logging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.UUID;

/**
 * 封装 SLF4J 并由 Logback 输出安全结构化日志。
 */
@SuppressWarnings("try")
public final class InfinityLogger {
    /** 单条安全详情允许写入日志的最大字符数。 */
    private static final int MAX_DETAIL_LENGTH = 1024;

    /** 实际执行日志输出的 SLF4J Logger。 */
    private final Logger delegate;

    /**
     * 使用指定 SLF4J Logger 创建日志门面。
     *
     * @param delegate 实际日志实现
     */
    private InfinityLogger(Logger delegate) {
        this.delegate = delegate;
    }

    /**
     * 为指定类型创建日志门面。
     *
     * @param owner 日志所属类型
     * @return 日志门面
     */
    public static InfinityLogger getLogger(Class<?> owner) {
        Objects.requireNonNull(owner, "owner 不能为空");
        return new InfinityLogger(LoggerFactory.getLogger(owner));
    }

    /**
     * 判断当前日志实现是否启用了 DEBUG 级别。
     *
     * @return 启用 DEBUG 时返回 {@code true}
     */
    public boolean isDebugEnabled() {
        return delegate.isDebugEnabled();
    }

    /**
     * 输出带完整上下文的 DEBUG 日志。
     *
     * @param event 事件名称
     * @param context 日志关联上下文
     * @param detail 仅包含安全元数据的详情
     */
    public void debug(String event, AgentLogContext context, String detail) {
        Objects.requireNonNull(event, "event 不能为空");
        Objects.requireNonNull(context, "context 不能为空");
        if (!delegate.isDebugEnabled()) {
            return;
        }
        try (InfinityMdcScope ignored = InfinityMdcScope.open(context)) {
            delegate.debug("event={} detail={}", event, sanitize(detail));
        }
    }

    /**
     * 输出任务级 INFO 日志。
     *
     * @param event 事件名称
     * @param threadId 会话标识
     * @param turnId 轮次标识
     * @param taskId 任务标识
     * @param detail 仅包含安全元数据的详情
     */
    public void info(
            String event,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            String detail
    ) {
        info(event, AgentLogContext.task(threadId, turnId, taskId), detail);
    }

    /**
     * 输出带完整上下文的 INFO 日志。
     *
     * @param event 事件名称
     * @param context 日志关联上下文
     * @param detail 仅包含安全元数据的详情
     */
    public void info(String event, AgentLogContext context, String detail) {
        Objects.requireNonNull(event, "event 不能为空");
        Objects.requireNonNull(context, "context 不能为空");
        try (InfinityMdcScope ignored = InfinityMdcScope.open(context)) {
            delegate.info("event={} detail={}", event, sanitize(detail));
        }
    }

    /**
     * 输出任务级 WARN 日志。
     *
     * @param event 事件名称
     * @param threadId 会话标识
     * @param turnId 轮次标识
     * @param taskId 任务标识
     * @param detail 仅包含安全元数据的详情
     */
    public void warn(
            String event,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            String detail
    ) {
        warn(event, AgentLogContext.task(threadId, turnId, taskId), detail);
    }

    /**
     * 输出带完整上下文的 WARN 日志。
     *
     * @param event 事件名称
     * @param context 日志关联上下文
     * @param detail 仅包含安全元数据的详情
     */
    public void warn(String event, AgentLogContext context, String detail) {
        Objects.requireNonNull(event, "event 不能为空");
        Objects.requireNonNull(context, "context 不能为空");
        try (InfinityMdcScope ignored = InfinityMdcScope.open(context)) {
            delegate.warn("event={} detail={}", event, sanitize(detail));
        }
    }

    /**
     * 输出任务级 ERROR 日志。
     *
     * <p>为避免第三方异常消息包含提示词、源码或凭证，日志只记录异常类型。</p>
     *
     * @param event 事件名称
     * @param threadId 会话标识
     * @param turnId 轮次标识
     * @param taskId 任务标识
     * @param error 异常对象
     */
    public void error(
            String event,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            Throwable error
    ) {
        error(event, AgentLogContext.task(threadId, turnId, taskId), error);
    }

    /**
     * 输出带完整上下文的 ERROR 日志。
     *
     * @param event 事件名称
     * @param context 日志关联上下文
     * @param error 异常对象
     */
    public void error(String event, AgentLogContext context, Throwable error) {
        Objects.requireNonNull(event, "event 不能为空");
        Objects.requireNonNull(context, "context 不能为空");
        String errorType = error == null ? "unknown" : error.getClass().getName();
        try (InfinityMdcScope ignored = InfinityMdcScope.open(context)) {
            delegate.error("event={} errorType={}", event, errorType);
        }
    }

    /**
     * 清理日志详情中的换行符并限制长度。
     *
     * <p>调用方仍然必须只传递安全元数据；该方法负责阻止日志伪造和异常大的日志行，
     * 不负责从任意正文中识别或脱敏 Secret。</p>
     *
     * @param detail 待记录的安全详情
     * @return 可写入单行日志的详情
     */
    private static String sanitize(String detail) {
        if (detail == null || detail.isBlank()) {
            return "-";
        }
        String sanitized = detail
                .replace('\r', ' ')
                .replace('\n', ' ')
                .replace('\t', ' ');
        if (sanitized.length() <= MAX_DETAIL_LENGTH) {
            return sanitized;
        }
        return sanitized.substring(0, MAX_DETAIL_LENGTH) + "...";
    }
}
