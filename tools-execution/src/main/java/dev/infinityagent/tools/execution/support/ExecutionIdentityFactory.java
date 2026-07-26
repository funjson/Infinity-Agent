package dev.infinityagent.tools.execution.support;

import dev.infinityagent.execution.model.ExecutionIdentity;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * 根据持久化 Step 与 Tool Call 身份生成可恢复的稳定 executionId。
 */
public final class ExecutionIdentityFactory {
    /**
     * 创建无状态身份工厂。
     */
    public ExecutionIdentityFactory() {
    }

    /**
     * 生成同一 Task attempt 重放时保持不变的执行身份。
     *
     * <p>Task attempt 来自持久化 Step fence；它不是某次 HTTP 派发或工具内部重试次数。
     * 同一 Task attempt 的恢复必须重建相同 executionId，新的 Task attempt 则必须使用新身份，
     * 从而避免旧执行者的晚到结果写入新租约。</p>
     *
     * @param call 工具调用
     * @param context 工具上下文
     * @return 稳定执行身份
     */
    public ExecutionIdentity create(ToolCall call, ToolContext context) {
        Objects.requireNonNull(call, "call 不能为空");
        Objects.requireNonNull(context, "context 不能为空");
        String seed = context.taskId() + ":" + context.taskAttempt() + ":"
                + context.stepId() + ":" + call.callId();
        String executionId = "exec-" + UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));
        return new ExecutionIdentity(
                executionId,
                context.threadId(),
                context.turnId(),
                context.taskId(),
                context.stepId(),
                call.callId(),
                context.taskAttempt()
        );
    }
}
