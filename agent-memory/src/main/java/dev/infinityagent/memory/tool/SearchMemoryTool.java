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
 * 先搜索紧凑记忆摘要，再由模型选择是否读取详细正文。
 */
public final class SearchMemoryTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "search_memory",
            "搜索历史经验的标题和摘要。记忆可能过期，重要事实必须用当前工具重新验证。",
            """
            {"type":"object","additionalProperties":false,"required":["query"],
             "properties":{"query":{"type":"string","minLength":1},
             "limit":{"type":"integer","minimum":1,"maximum":20,"default":5}}}
            """,
            ToolSideEffect.READ_ONLY,
            ToolRisk.LOW,
            ToolParallelism.PARALLEL_SAFE,
            ToolIdempotency.IDEMPOTENT,
            Duration.ofSeconds(10)
    );

    private final MemoryStore store;
    private final MemoryToolArgumentCodec codec;

    /** 创建记忆搜索工具。 */
    public SearchMemoryTool(MemoryStore store, MemoryToolArgumentCodec codec) {
        this.store = Objects.requireNonNull(store, "store 不能为空");
        this.codec = Objects.requireNonNull(codec, "codec 不能为空");
    }

    /** 返回只读、幂等和并行安全的搜索工具定义。 */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /** 搜索 ACTIVE 记忆并只返回路由摘要。 */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        SearchMemoryArguments arguments = codec.decodeSearch(call.argumentsJson());
        return ToolResult.success(
                call.callId(),
                codec.encodeSearchResult(store.search(arguments.query(), arguments.limit()))
        );
    }
}
