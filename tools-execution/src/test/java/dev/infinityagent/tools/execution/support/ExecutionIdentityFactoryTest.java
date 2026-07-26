package dev.infinityagent.tools.execution.support;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** 验证 executionId 使用持久化 Task attempt 作为旧执行者围栏。 */
class ExecutionIdentityFactoryTest {
    /** 验证同一 attempt 恢复保持身份，新 attempt 不会复用旧执行。 */
    @Test
    void derivesIdentityFromTaskAttempt() {
        UUID threadId = UUID.randomUUID();
        UUID turnId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID stepId = UUID.randomUUID();
        ToolCall call = new ToolCall("call-1", "exec_process", "{}");
        ExecutionIdentityFactory factory = new ExecutionIdentityFactory();

        var first = factory.create(call, context(threadId, turnId, taskId, stepId, 1));
        var replay = factory.create(call, context(threadId, turnId, taskId, stepId, 1));
        var adopted = factory.create(call, context(threadId, turnId, taskId, stepId, 2));

        assertEquals(first.executionId(), replay.executionId());
        assertEquals(1, first.taskAttempt());
        assertNotEquals(first.executionId(), adopted.executionId());
        assertEquals(2, adopted.taskAttempt());
    }

    /** 创建只改变 Task attempt 的工具上下文。 */
    private static ToolContext context(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            int taskAttempt
    ) {
        return new ToolContext(
                threadId,
                turnId,
                taskId,
                stepId,
                "snapshot",
                "workspace-revision",
                taskAttempt,
                CancellationSignal.NONE
        );
    }
}
