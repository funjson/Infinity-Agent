package dev.infinityagent.controlplane;


import dev.infinityagent.controlplane.api.ApiExceptionHandler;
import dev.infinityagent.controlplane.api.ThreadController;
import dev.infinityagent.controlplane.application.AgentFacade;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.model.ModelRef;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ThreadControllerTest {

    @Test
    void createsAThread() throws Exception {
        AgentFacade facade = mock(AgentFacade.class);
        UUID threadId = UUID.randomUUID();
        when(facade.createThread(anyString(), anyString())).thenReturn(AgentThread.create(
                threadId,
                new ModelRef("fake", "deterministic-v1"),
                Instant.parse("2026-01-01T00:00:00Z")
        ));

        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new ThreadController(facade))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        mockMvc.perform(post("/api/v1/threads")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"providerId\":\"fake\",\"modelId\":\"deterministic-v1\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(threadId.toString()))
                .andExpect(jsonPath("$.status").value("CREATED"));
    }

    @Test
    void rejectsBlankProvider() throws Exception {
        AgentFacade facade = mock(AgentFacade.class);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new ThreadController(facade))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        mockMvc.perform(post("/api/v1/threads")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"providerId\":\"\",\"modelId\":\"deterministic-v1\"}"))
                .andExpect(status().isBadRequest());
    }
}
