package dev.infinityagent.memory.tool;

import dev.infinityagent.memory.spi.MemoryStore;
import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;

import java.time.Duration;
import java.util.Objects;

/**
 * 按搜索结果标识渐进读取一份长期记忆正文。
 */
public final class ReadMemoryTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "read_memory",
            "读取一份历史记忆的详情、来源和时效状态；STALE 内容必须重新验证。",
            """
            {"type":"object","additionalProperties":false,"required":["memoryId"],
             "properties":{"memoryId":{"type":"string","format":"uuid"}}}
            """,
            ToolSideEffect.READ_ONLY,
            ToolRisk.LOW,
            ToolParallelism.PARALLEL_SAFE,
            ToolIdempotency.IDEMPOTENT,
            Duration.ofSeconds(10)
    );

    private final MemoryStore store;
    private final MemoryToolArgumentCodec codec;

    /** 创建记忆读取工具。 */
    public ReadMemoryTool(MemoryStore store, MemoryToolArgumentCodec codec) {
        this.store = Objects.requireNonNull(store, "store 不能为空");
        this.codec = Objects.requireNonNull(codec, "codec 不能为空");
    }

    /** 返回只读、幂等和并行安全的读取工具定义。 */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /** 按标识读取记忆，不把不存在或已退役内容伪装成成功。 */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        ReadMemoryArguments arguments = codec.decodeRead(call.argumentsJson());
        return store.find(arguments.memoryId())
                .map(document -> ToolResult.success(
                        call.callId(),
                        codec.encodeDocument(document)
                ))
                .orElseGet(() -> ToolResult.modelVisibleFailure(
                        call.callId(),
                        "MEMORY_NOT_FOUND",
                        "记忆不存在或已经退役"
                ));
    }
}
