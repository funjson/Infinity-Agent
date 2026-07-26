package dev.infinityagent.runtime.tool;

import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 搜索并激活延迟工具，使其完整定义从下一个 Step 起对模型可见。
 */
public final class ToolSearchTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "tool_search",
            "按能力搜索未直接公开的工具；命中工具会从下一步起加入可调用目录。",
            """
            {"type":"object","additionalProperties":false,"required":["query"],
             "properties":{"query":{"type":"string","minLength":1},
             "limit":{"type":"integer","minimum":1,"maximum":12,"default":5}}}
            """,
            ToolSideEffect.READ_ONLY,
            ToolRisk.LOW,
            ToolParallelism.PARALLEL_SAFE,
            ToolIdempotency.IDEMPOTENT,
            Duration.ofSeconds(10)
    );

    private final ToolCatalogState catalogState;
    private final ToolActivationStore activationStore;
    private final ToolSearchCodec codec;
    private final Clock clock;

    /** 创建渐进工具搜索入口。 */
    public ToolSearchTool(
            ToolCatalogState catalogState,
            ToolActivationStore activationStore,
            ToolSearchCodec codec,
            Clock clock
    ) {
        this.catalogState = Objects.requireNonNull(catalogState, "catalogState 不能为空");
        this.activationStore = Objects.requireNonNull(
                activationStore,
                "activationStore 不能为空"
        );
        this.codec = Objects.requireNonNull(codec, "codec 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
    }

    /** 返回始终直接公开的只读搜索工具定义。 */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /** 搜索延迟工具并持久化 Thread 级激活集合。 */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        ToolSearchQuery query = codec.decode(call.argumentsJson());
        List<AgentTool> matches = catalogState.search(query.query(), query.limit());
        activationStore.activate(
                context.threadId(),
                context.stepId(),
                matches.stream().map(tool -> tool.definition().name())
                        .collect(java.util.stream.Collectors.toCollection(
                                java.util.LinkedHashSet::new
                        )),
                clock.instant()
        );
        return ToolResult.success(call.callId(), codec.encode(matches));
    }
}
