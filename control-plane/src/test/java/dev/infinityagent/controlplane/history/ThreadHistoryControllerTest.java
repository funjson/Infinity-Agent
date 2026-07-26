package dev.infinityagent.controlplane.history;

import dev.infinityagent.controlplane.api.ApiExceptionHandler;
import dev.infinityagent.controlplane.application.AgentFacade;
import dev.infinityagent.rollout.history.ThreadHistoryService;
import dev.infinityagent.rollout.history.ThreadRollbackCommand;
import dev.infinityagent.rollout.history.ThreadRollbackException;
import dev.infinityagent.rollout.history.ThreadRollbackFailure;
import dev.infinityagent.rollout.history.ThreadRollbackResult;
import dev.infinityagent.rollout.history.ThreadRollbackStore;
import dev.infinityagent.rollout.store.RolloutStore;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 验证 History API 的 head fencing、幂等命令映射和稳定失败响应。
 */
class ThreadHistoryControllerTest {
    private static final Instant FIXED_TIME = Instant.parse("2026-07-22T00:00:00Z");

    /** 验证 head 查询返回 Store 已提交的 canonical sequence。 */
    @Test
    void returnsCanonicalHead() throws Exception {
        Fixture fixture = fixture();
        UUID threadId = UUID.randomUUID();
        when(fixture.rolloutStore().headSequence(threadId)).thenReturn(12L);

        fixture.mockMvc().perform(get(
                        "/api/v1/threads/{threadId}/history/head",
                        threadId
                ))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.threadId").value(threadId.toString()))
                .andExpect(jsonPath("$.headSequence").value(12));
    }

    /** 验证没有 canonical Rollout 的 Legacy Thread 不会返回可用的零 head。 */
    @Test
    void rejectsUnavailableCanonicalHistory() throws Exception {
        Fixture fixture = fixture();
        UUID threadId = UUID.randomUUID();
        when(fixture.rolloutStore().headSequence(threadId)).thenReturn(0L);

        fixture.mockMvc().perform(get(
                        "/api/v1/threads/{threadId}/history/head",
                        threadId
                ))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("THREAD_HISTORY_UNAVAILABLE"));
    }

    /** 验证 HTTP 请求精确转换为带 expected head 和稳定 eventId 的回滚命令。 */
    @Test
    void commitsRollbackWithOptimisticFence() throws Exception {
        Fixture fixture = fixture();
        UUID threadId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        when(fixture.rollbackStore().rollback(any())).thenReturn(
                new ThreadRollbackResult(13, 2, 2)
        );

        fixture.mockMvc().perform(post(
                        "/api/v1/threads/{threadId}/history/rollback",
                        threadId
                )
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"numTurns":2,"expectedHeadSequence":12,"eventId":"%s"}
                                """.formatted(eventId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.markerSequence").value(13))
                .andExpect(jsonPath("$.historyRevision").value(2))
                .andExpect(jsonPath("$.numTurns").value(2));

        ArgumentCaptor<ThreadRollbackCommand> command = ArgumentCaptor.forClass(
                ThreadRollbackCommand.class
        );
        verify(fixture.rollbackStore()).rollback(command.capture());
        assertThat(command.getValue().threadId()).isEqualTo(threadId);
        assertThat(command.getValue().eventId()).isEqualTo(eventId);
        assertThat(command.getValue().expectedHeadSequence()).isEqualTo(12);
        assertThat(command.getValue().createdAt()).isEqualTo(FIXED_TIME);
    }

    /** 验证活动 Turn 拒绝不会回显 Store 的内部异常消息。 */
    @Test
    void mapsActiveTurnToStableConflict() throws Exception {
        Fixture fixture = fixture();
        UUID threadId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        when(fixture.rollbackStore().rollback(any())).thenThrow(
                new ThreadRollbackException(
                        ThreadRollbackFailure.ACTIVE_TURN,
                        "内部活动任务标识绝不能进入响应"
                )
        );

        MvcResult response = fixture.mockMvc().perform(post(
                        "/api/v1/threads/{threadId}/history/rollback",
                        threadId
                )
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"numTurns":1,"expectedHeadSequence":12,"eventId":"%s"}
                                """.formatted(eventId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("THREAD_HISTORY_ACTIVE_TURN"))
                .andExpect(jsonPath("$.reason").value("ACTIVE_TURN"))
                .andReturn();

        assertThat(response.getResponse().getContentAsString())
                .doesNotContain("内部活动任务标识");
    }

    /** 创建使用纯接口 Mock 和固定时钟的 MVC 测试夹具。 */
    private static Fixture fixture() {
        AgentFacade facade = mock(AgentFacade.class);
        RolloutStore rolloutStore = mock(RolloutStore.class);
        ThreadRollbackStore rollbackStore = mock(ThreadRollbackStore.class);
        ThreadHistoryController controller = new ThreadHistoryController(
                facade,
                rolloutStore,
                new ThreadHistoryService(rollbackStore),
                Clock.fixed(FIXED_TIME, ZoneOffset.UTC)
        );
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(
                        new ThreadHistoryExceptionHandler(),
                        new ApiExceptionHandler()
                )
                .build();
        return new Fixture(mockMvc, rolloutStore, rollbackStore);
    }

    /** 保存 MVC、Rollout 查询和回滚端口测试替身。 */
    private record Fixture(
            MockMvc mockMvc,
            RolloutStore rolloutStore,
            ThreadRollbackStore rollbackStore
    ) {
    }
}
