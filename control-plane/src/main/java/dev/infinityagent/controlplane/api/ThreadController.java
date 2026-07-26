package dev.infinityagent.controlplane.api;

import dev.infinityagent.controlplane.application.AgentFacade;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.runtime.submission.SubmissionReceipt;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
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
     * 向指定 Thread 提交用户输入并启动新的 Turn。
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
     * 启动一个受只读工具目录约束的独立 ReviewTask。
     */
    @PostMapping("/{threadId}/reviews")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SubmissionResponse submitReview(
            @PathVariable UUID threadId,
            @Valid @RequestBody ReviewRequest request
    ) {
        return SubmissionResponse.from(facade.submitReview(threadId, request.scope()));
    }

    /**
     * 向指定的活动 Turn 显式追加 Steer 输入。
     */
    @PostMapping("/{threadId}/turns/{expectedTurnId}/steer")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SubmissionResponse steerTurn(
            @PathVariable UUID threadId,
            @PathVariable UUID expectedTurnId,
            @Valid @RequestBody SteerTurnRequest request
    ) {
        return SubmissionResponse.from(facade.steerTurn(
                threadId,
                expectedTurnId,
                request.messageId(),
                request.message()
        ));
    }

    /**
     * 描述创建 Agent Thread 所需的模型供应商和模型标识。
     */
    public record CreateThreadRequest(
            @NotBlank @Size(max = ModelRef.MAX_PROVIDER_ID_LENGTH) String providerId,
            @NotBlank @Size(max = ModelRef.MAX_MODEL_ID_LENGTH) String modelId,
            @Size(max = WorkspaceRef.MAX_WORKSPACE_ID_LENGTH) String workspaceId,
            @Size(max = WorkspaceRef.MAX_WORKING_DIRECTORY_LENGTH) String workingDirectory
    ) {
    }

    /**
     * 描述 ReviewTask 的可选审查范围。
     *
     * @param scope 审查范围或补充要求
     */
    public record ReviewRequest(@Size(max = 16_384) String scope) {
        /**
         * 保留可选审查范围；空值由应用服务转换为默认全量审查。
         */
        public ReviewRequest {
            // Bean Validation 负责长度；应用服务负责空值默认语义。
        }
    }
    /**
     * 描述提交给 Agent Thread 的原始用户消息；正文限制由统一 {@code RunTurnCommand} 校验。
     */
    public record RunTurnRequest(String message) {
    }
    /**
     * 描述显式 Steer 输入及可选客户端幂等消息标识。
     */
    public record SteerTurnRequest(UUID messageId, String message) {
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
