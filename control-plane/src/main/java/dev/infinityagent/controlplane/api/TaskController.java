package dev.infinityagent.controlplane.api;

import dev.infinityagent.controlplane.application.AgentFacade;
import dev.infinityagent.domain.task.AgentTask;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

/**
 * 提供任务查询和中断的 HTTP 接口。
 */
@RestController
@RequestMapping("/api/v1/tasks")
public class TaskController {
    private final AgentFacade facade;
    /**
     * 创建 Task HTTP 控制器，并注入应用服务门面。
     */
    public TaskController(AgentFacade facade) {
        this.facade = facade;
    }
    /**
     * 查询 Agent Task，不存在时抛出业务异常。
     */

    @GetMapping("/{taskId}")
    public TaskResponse getTask(@PathVariable UUID taskId) {
        return TaskResponse.from(facade.getTask(taskId));
    }
    /**
     * 请求中断指定执行单元。
     */

    @PostMapping("/{taskId}:interrupt")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public InterruptResponse interrupt(@PathVariable UUID taskId) {
        return new InterruptResponse(taskId, facade.interruptTask(taskId));
    }
    /**
     * 描述任务中断请求是否被 Runtime 接受。
     */
    public record InterruptResponse(UUID taskId, boolean accepted) {
    }
    /**
     * 描述控制面对外返回的任务类型、状态、恢复进度和租约信息。
     */
    public record TaskResponse(
            UUID id,
            UUID threadId,
            UUID turnId,
            String kind,
            String status,
            int attempt,
            int lastCompletedStep,
            String leaseOwner,
            Instant leaseExpiresAt,
            Instant createdAt,
            Instant updatedAt
    ) {
        /**
         * 把 Agent 任务领域对象转换为 HTTP 任务响应。
         */
        static TaskResponse from(AgentTask task) {
            return new TaskResponse(
                    task.id(),
                    task.threadId(),
                    task.turnId(),
                    task.kind().name(),
                    task.status().name(),
                    task.attempt(),
                    task.lastCompletedStep(),
                    task.leaseOwner(),
                    task.leaseExpiresAt(),
                    task.createdAt(),
                    task.updatedAt()
            );
        }
    }
}
