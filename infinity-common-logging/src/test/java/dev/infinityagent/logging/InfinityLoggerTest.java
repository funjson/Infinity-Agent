package dev.infinityagent.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证统一日志门面的上下文隔离、单行输出和异常脱敏约束。
 */
final class InfinityLoggerTest {
    private Logger delegate;
    private ListAppender<ILoggingEvent> appender;
    private InfinityLogger logger;

    /**
     * 为每个用例安装独立内存 Appender，避免读取控制面 Logback 配置。
     */
    @BeforeEach
    void setUp() {
        delegate = (Logger) LoggerFactory.getLogger(InfinityLoggerTest.class);
        delegate.setLevel(Level.DEBUG);
        delegate.setAdditive(false);
        appender = new ListAppender<>() {
            /**
             * 在日志作用域关闭前固化 MDC，模拟异步 Appender 的延迟消费边界。
             *
             * @param eventObject 当前日志事件
             */
            @Override
            protected void append(ILoggingEvent eventObject) {
                eventObject.prepareForDeferredProcessing();
                super.append(eventObject);
            }
        };
        appender.start();
        delegate.addAppender(appender);
        logger = InfinityLogger.getLogger(InfinityLoggerTest.class);
        MDC.clear();
    }

    /**
     * 移除测试 Appender 并清理线程 MDC，防止用例相互污染。
     */
    @AfterEach
    void tearDown() {
        delegate.detachAppender(appender);
        appender.stop();
        MDC.clear();
    }

    /**
     * 日志事件应携带完整 Agent 关联字段，并在调用结束后恢复进入前的 MDC。
     */
    @Test
    void writesAgentContextAndRestoresPreviousMdc() {
        UUID threadId = UUID.randomUUID();
        UUID turnId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID stepId = UUID.randomUUID();
        MDC.put("taskId", "outer-task");

        AgentLogContext context = AgentLogContext.task(threadId, turnId, taskId)
                .withTrace("trace-1")
                .withStep(stepId)
                .withToolCall("call-1");
        logger.info("infinity.agent.test", context, "status=ok");

        ILoggingEvent event = appender.list.getFirst();
        assertEquals("trace-1", event.getMDCPropertyMap().get("traceId"));
        assertEquals(threadId.toString(), event.getMDCPropertyMap().get("agentThreadId"));
        assertEquals(turnId.toString(), event.getMDCPropertyMap().get("turnId"));
        assertEquals(taskId.toString(), event.getMDCPropertyMap().get("taskId"));
        assertEquals(stepId.toString(), event.getMDCPropertyMap().get("stepId"));
        assertEquals("call-1", event.getMDCPropertyMap().get("toolCallId"));
        assertEquals("outer-task", MDC.get("taskId"));
        assertNull(MDC.get("agentThreadId"));
    }

    /**
     * 详情必须转为单行并限制长度，异常日志只能暴露异常类型而不能暴露异常正文。
     */
    @Test
    void sanitizesDetailsAndDoesNotLogExceptionMessage() {
        String longDetail = "first\r\nsecond\t" + "x".repeat(1100);
        logger.info("infinity.agent.long_detail", AgentLogContext.empty(), longDetail);
        logger.error(
                "infinity.agent.failure",
                AgentLogContext.empty(),
                new IllegalStateException("敏感异常正文")
        );

        String detailMessage = appender.list.get(0).getFormattedMessage();
        assertFalse(detailMessage.contains("\r"));
        assertFalse(detailMessage.contains("\n"));
        assertFalse(detailMessage.contains("\t"));
        assertTrue(detailMessage.endsWith("..."));

        String errorMessage = appender.list.get(1).getFormattedMessage();
        assertTrue(errorMessage.contains(IllegalStateException.class.getName()));
        assertFalse(errorMessage.contains("敏感异常正文"));
    }
}
