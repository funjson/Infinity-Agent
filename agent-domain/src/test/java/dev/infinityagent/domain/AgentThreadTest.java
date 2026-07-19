package dev.infinityagent.domain;


import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AgentThreadTest {

    @Test
    void supportsTheExpectedHappyPathTransitions() {
        Instant t0 = Instant.parse("2026-01-01T00:00:00Z");
        AgentThread created = AgentThread.create(UUID.randomUUID(), new ModelRef("fake", "deterministic-v1"), t0);

        AgentThread running = created.transitionTo(ThreadStatus.RUNNING, t0.plusSeconds(1));
        AgentThread idle = running.transitionTo(ThreadStatus.IDLE, t0.plusSeconds(2));

        assertEquals(ThreadStatus.IDLE, idle.status());
        assertEquals(2, idle.version());
    }

    @Test
    void rejectsTransitionOutOfATerminalState() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        AgentThread archived = AgentThread.create(
                UUID.randomUUID(),
                new ModelRef("fake", "deterministic-v1"),
                now
        ).transitionTo(ThreadStatus.RUNNING, now.plusSeconds(1))
                .transitionTo(ThreadStatus.IDLE, now.plusSeconds(2))
                .transitionTo(ThreadStatus.ARCHIVED, now.plusSeconds(3));

        assertThrows(
                IllegalStateException.class,
                () -> archived.transitionTo(ThreadStatus.RUNNING, now.plusSeconds(4))
        );
    }

    /**
     * 验证逻辑工作区路径在 Windows 输入下仍使用跨平台正斜杠表示。
     */
    @Test
    void normalizesLogicalWorkspacePathToPortableSeparators() {
        WorkspaceRef workspace = new WorkspaceRef("fixture", "module\\src");

        assertEquals("module/src", workspace.workingDirectory());
    }
}
