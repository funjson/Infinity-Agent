package dev.infinityagent.controlplane.api;

import dev.infinityagent.controlplane.application.AgentFacade;
import dev.infinityagent.controlplane.stream.DurableEventStreamService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Objects;
import java.util.UUID;

/**
 * 提供可通过 Last-Event-ID 恢复的客户端安全 Agent Item 事件流。
 */
@RestController
@RequestMapping("/api/v1/threads")
public class EventStreamController {
    private final AgentFacade facade;
    private final DurableEventStreamService eventStreamService;

    /**
     * 创建事件流控制器。
     *
     * @param facade Thread 查询门面
     * @param eventStreamService 持久化 SSE 服务
     */
    public EventStreamController(
            AgentFacade facade,
            DurableEventStreamService eventStreamService
    ) {
        this.facade = Objects.requireNonNull(facade, "facade must not be null");
        this.eventStreamService = Objects.requireNonNull(
                eventStreamService,
                "eventStreamService must not be null"
        );
    }

    /**
     * 从客户端已确认事件之后回放并持续发送新 Item。
     *
     * @param threadId Thread 标识
     * @param lastEventId 可选 SSE Last-Event-ID
     * @return 异步 SSE emitter
     */
    @GetMapping(value = "/{threadId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @PathVariable UUID threadId,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId
    ) {
        facade.getThread(threadId);
        return eventStreamService.open(threadId, parseCursor(lastEventId));
    }

    /** 把缺省或十进制 Last-Event-ID 转换为排他游标。 */
    private static long parseCursor(String value) {
        if (value == null || value.isBlank()) {
            return 0L;
        }
        try {
            long cursor = Long.parseLong(value);
            if (cursor < 0) {
                throw new IllegalArgumentException("Last-Event-ID must not be negative");
            }
            return cursor;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Last-Event-ID must be a decimal sequence", invalid);
        }
    }
}
