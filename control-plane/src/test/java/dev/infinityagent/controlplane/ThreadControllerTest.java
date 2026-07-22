package dev.infinityagent.controlplane;

import dev.infinityagent.controlplane.api.ApiExceptionHandler;
import dev.infinityagent.controlplane.api.ThreadController;
import dev.infinityagent.controlplane.api.error.ModelNotRegisteredException;
import dev.infinityagent.controlplane.application.AgentFacade;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.runtime.api.RunTurnCommand;
import dev.infinityagent.runtime.exception.AgentThreadNotFoundException;
import dev.infinityagent.runtime.exception.UserInputRejectedException;
import dev.infinityagent.runtime.scheduler.TaskHandle;
import dev.infinityagent.runtime.submission.SubmissionDisposition;
import dev.infinityagent.runtime.submission.SubmissionReceipt;
import dev.infinityagent.workspace.path.WorkspaceAccessException;
import dev.infinityagent.workspace.path.WorkspaceAccessFailure;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 使用真实 Spring MVC 映射验证控制面对外协议、稳定错误码和敏感信息边界。
 */
class ThreadControllerTest {

    /**
     * 已登记模型和工作区通过应用服务后应返回 201 Thread 快照。
     */
    @Test
    void 创建Thread返回持久化会话快照() throws Exception {
        AgentFacade facade = mock(AgentFacade.class);
        UUID threadId = UUID.randomUUID();
        when(facade.createThread(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(AgentThread.create(
                        threadId,
                        new ModelRef("deepseek", "deepseek-chat"),
                        new WorkspaceRef("fixture", "module/src"),
                        Instant.parse("2026-01-01T00:00:00Z")
                ));

        mockMvc(facade).perform(post("/api/v1/threads")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"providerId":"deepseek","modelId":"deepseek-chat",
                                 "workspaceId":"fixture","workingDirectory":"module/src"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(threadId.toString()))
                .andExpect(jsonPath("$.workspaceId").value("fixture"))
                .andExpect(jsonPath("$.workingDirectory").value("module/src"))
                .andExpect(jsonPath("$.status").value("CREATED"));
    }

    /**
     * 生产输入协议只返回 202 回执，不阻塞等待模型或工具完成。
     */
    @Test
    void 异步提交Turn返回202回执() throws Exception {
        AgentFacade facade = mock(AgentFacade.class);
        UUID threadId = UUID.randomUUID();
        UUID turnId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID submissionId = UUID.randomUUID();
        when(facade.submitTurn(threadId, "继续分析")).thenReturn(new SubmissionReceipt(
                submissionId,
                threadId,
                turnId,
                taskId,
                SubmissionDisposition.STARTED,
                TaskHandle.detached(taskId)
        ));

        mockMvc(facade).perform(post("/api/v1/threads/{threadId}/turns", threadId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"继续分析\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.submissionId").value(submissionId.toString()))
                .andExpect(jsonPath("$.turnId").value(turnId.toString()))
                .andExpect(jsonPath("$.taskId").value(taskId.toString()))
                .andExpect(jsonPath("$.disposition").value("STARTED"));
    }

    /**
     * 阻塞式 turns:run 不是生产控制面协议，必须保持不可路由。
     */
    @Test
    void 阻塞式Turn端点不存在() throws Exception {
        mockMvc(mock(AgentFacade.class))
                .perform(post("/api/v1/threads/{threadId}/turns:run", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"不能阻塞\"}"))
                .andExpect(status().isNotFound());
    }

    /**
     * 输入拒绝响应必须返回稳定字符统计，且不得回显用户正文。
     */
    @Test
    void 超限输入返回稳定统计但不回显正文() throws Exception {
        AgentFacade facade = mock(AgentFacade.class);
        UUID threadId = UUID.randomUUID();
        String secretInput = "绝不能出现在响应中的用户正文";
        when(facade.submitTurn(threadId, secretInput)).thenThrow(
                UserInputRejectedException.tooLarge(
                        RunTurnCommand.MAX_USER_INPUT_TEXT_CHARACTERS + 1,
                        RunTurnCommand.MAX_USER_INPUT_TEXT_CHARACTERS
                )
        );

        MvcResult result = mockMvc(facade)
                .perform(post("/api/v1/threads/{threadId}/turns", threadId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"" + secretInput + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("input_too_large"))
                .andExpect(jsonPath("$.max_chars").value(
                        RunTurnCommand.MAX_USER_INPUT_TEXT_CHARACTERS
                ))
                .andExpect(jsonPath("$.actual_chars").value(
                        RunTurnCommand.MAX_USER_INPUT_TEXT_CHARACTERS + 1
                ))
                .andReturn();

        assertFalse(result.getResponse().getContentAsString().contains(secretInput));
    }

    /**
     * 空白输入必须由 RunTurnCommand 语义映射为 INPUT_REQUIRED，而不是通用校验错误。
     */
    @Test
    void 空白输入返回InputRequired() throws Exception {
        AgentFacade facade = mock(AgentFacade.class);
        UUID threadId = UUID.randomUUID();
        when(facade.submitTurn(threadId, "   ")).thenThrow(
                UserInputRejectedException.blank(RunTurnCommand.MAX_USER_INPUT_TEXT_CHARACTERS)
        );

        mockMvc(facade).perform(post("/api/v1/threads/{threadId}/turns", threadId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("input_required"))
                .andExpect(jsonPath("$.actual_chars").value(0));
    }

    /**
     * Runtime 的稳定 Thread 缺失异常必须映射为 404，且响应不能回显内部异常正文。
     */
    @Test
    void 缺失Thread返回稳定404() throws Exception {
        AgentFacade facade = mock(AgentFacade.class);
        UUID threadId = UUID.randomUUID();
        when(facade.submitTurn(threadId, "继续执行")).thenThrow(
                new AgentThreadNotFoundException(threadId)
        );

        MvcResult result = mockMvc(facade)
                .perform(post("/api/v1/threads/{threadId}/turns", threadId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"继续执行\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("THREAD_NOT_FOUND"))
                .andReturn();

        assertFalse(result.getResponse().getContentAsString().contains(threadId.toString()));
    }

    /**
     * 未登记精确模型必须返回固定错误，不暴露底层模型目录异常正文。
     */
    @Test
    void 未登记精确模型返回稳定错误() throws Exception {
        AgentFacade facade = mock(AgentFacade.class);
        ModelRef modelRef = new ModelRef("unknown-provider", "unknown-model");
        when(facade.createThread(anyString(), anyString(), any(), any())).thenThrow(
                new ModelNotRegisteredException(
                        modelRef,
                        new ModelException(ModelErrorKind.UNSUPPORTED_CAPABILITY, "内部目录细节")
                )
        );

        MvcResult result = mockMvc(facade).perform(post("/api/v1/threads")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"providerId\":\"unknown-provider\",\"modelId\":\"unknown-model\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MODEL_NOT_REGISTERED"))
                .andReturn();

        assertFalse(result.getResponse().getContentAsString().contains("内部目录细节"));
    }

    /**
     * 工作区拒绝仅返回稳定分类，不能暴露宿主机路径或底层异常正文。
     */
    @Test
    void 工作区安全拒绝不泄露路径() throws Exception {
        AgentFacade facade = mock(AgentFacade.class);
        when(facade.createThread(anyString(), anyString(), anyString(), anyString())).thenThrow(
                new WorkspaceAccessException(
                        WorkspaceAccessFailure.PARENT_TRAVERSAL_DENIED,
                        "敏感宿主机路径 C:\\Users\\secret"
                )
        );

        MvcResult result = mockMvc(facade).perform(post("/api/v1/threads")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"providerId":"deepseek","modelId":"deepseek-chat",
                                 "workspaceId":"fixture","workingDirectory":"../secret"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WORKSPACE_REJECTED"))
                .andExpect(jsonPath("$.reason").value("PARENT_TRAVERSAL_DENIED"))
                .andReturn();

        assertFalse(result.getResponse().getContentAsString().contains("C:\\Users\\secret"));
    }

    /**
     * 状态冲突与调度容量错误必须使用不同的稳定状态码和错误码。
     */
    @Test
    void 状态冲突和容量耗尽使用稳定映射() throws Exception {
        UUID threadId = UUID.randomUUID();
        AgentFacade conflictFacade = mock(AgentFacade.class);
        when(conflictFacade.submitTurn(threadId, "冲突")).thenThrow(
                new IllegalStateException("不应暴露的状态机细节")
        );
        MvcResult conflict = mockMvc(conflictFacade)
                .perform(post("/api/v1/threads/{threadId}/turns", threadId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"冲突\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("THREAD_STATE_CONFLICT"))
                .andReturn();
        assertFalse(conflict.getResponse().getContentAsString().contains("状态机细节"));

        AgentFacade capacityFacade = mock(AgentFacade.class);
        when(capacityFacade.submitTurn(threadId, "容量")).thenThrow(
                new RejectedExecutionException("内部队列实现")
        );
        mockMvc(capacityFacade)
                .perform(post("/api/v1/threads/{threadId}/turns", threadId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"容量\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("AGENT_CAPACITY_EXHAUSTED"));
    }

    /**
     * 创建带统一异常处理器的独立 MockMvc，验证真实 Spring MVC 路由与序列化。
     *
     * @param facade 控制器使用的应用服务替身
     * @return 可执行 HTTP 场景的 MockMvc
     */
    private static MockMvc mockMvc(AgentFacade facade) {
        return MockMvcBuilders.standaloneSetup(new ThreadController(facade))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
    }
}
