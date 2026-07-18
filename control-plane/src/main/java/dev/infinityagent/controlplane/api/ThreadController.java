package dev.infinityagent.controlplane.api;

import dev.infinityagent.controlplane.application.AgentFacade;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.runtime.api.RunTurnResult;
import dev.infinityagent.runtime.submission.SubmissionReceipt;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 提供 Agent Thread 创建、查询和提交轮次的 HTTP 接口。
 */
@RestController
@RequestMapping("/api/v1/threads")
public class ThreadController {
    private final AgentFacade facade;
    /**
     * 创建 Thread HTTP 控制器，并注入应用服务门面。
     */
    public ThreadController(AgentFacade facade) {
        this.facade = facade;
    }
    /**
     * 创建新的持久化 Agent Thread。
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ThreadResponse createThread(@Valid @RequestBody CreateThreadRequest request) {
        return ThreadResponse.from(facade.createThread(
                request.providerId(),
                request.modelId(),
                request.workspaceId(),
                request.workingDirectory()
        ));
    }
    /**
     * 查询 Agent Thread，不存在时抛出业务异常。
     */
    @GetMapping("/{threadId}")
    public ThreadResponse getThread(@PathVariable UUID threadId) {
        return ThreadResponse.from(facade.getThread(threadId));
    }
    /**
     * 查询指定 Thread 的追加式生命周期事件。
     */
    @GetMapping("/{threadId}/items")
    public List<AgentItem> listItems(@PathVariable UUID threadId) {
        return facade.listItems(threadId);
    }

    /**
     * 向指定 Thread 提交用户输入；活动任务存在时可能转化为 Steer。
     */
    @PostMapping("/{threadId}/turns")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SubmissionResponse submitTurn(
            @PathVariable UUID threadId,
            @Valid @RequestBody RunTurnRequest request
    ) {
        return SubmissionResponse.from(facade.submitTurn(threadId, request.message()));
    }

    /**
     * 同步提交并等待一个 Agent Turn 到达持久化终态。
     */
    @PostMapping("/{threadId}/turns:run")
    public RunTurnResult runTurn(
            @PathVariable UUID threadId,
            @Valid @RequestBody RunTurnRequest request
    ) {
        return facade.runTurn(threadId, request.message());
    }
    /**
     * 描述创建 Agent Thread 所需的模型供应商和模型标识。
     */
    public record CreateThreadRequest(
            @NotBlank String providerId,
            @NotBlank String modelId,
            String workspaceId,
            String workingDirectory
    ) {
    }
    /**
     * 描述提交给 Agent Thread 的用户消息。
     */
    public record RunTurnRequest(@NotBlank String message) {
    }
    /**
     * 描述一次输入提交对应的会话、轮次、任务和 START 或 STEER 处理方式。
     */
    public record SubmissionResponse(
            UUID submissionId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            String disposition
    ) {
        /**
         * 把 Runtime 提交回执转换为 HTTP 提交响应。
         */
        static SubmissionResponse from(SubmissionReceipt receipt) {
            return new SubmissionResponse(
                    receipt.submissionId(),
                    receipt.threadId(),
                    receipt.turnId(),
                    receipt.taskId(),
                    receipt.disposition().name()
            );
        }
    }
    /**
     * 描述控制面对外返回的 Agent Thread 模型、状态和版本信息。
     */
    public record ThreadResponse(
            UUID id,
            String providerId,
            String modelId,
            String workspaceId,
            String workingDirectory,
            String status,
            long version
    ) {
        /**
         * 把 Agent 会话领域对象转换为 HTTP 会话响应。
         */
        static ThreadResponse from(AgentThread thread) {
            return new ThreadResponse(
                    thread.id(),
                    thread.modelRef().providerId(),
                    thread.modelRef().modelId(),
                    thread.workspaceRef().workspaceId(),
                    thread.workspaceRef().workingDirectory(),
                    thread.status().name(),
                    thread.version()
            );
        }
    }
}
