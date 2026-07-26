package dev.infinityagent.contextsource;

import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.catalog.ToolCatalogMetadata;
import dev.infinityagent.tool.catalog.ToolExposure;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;

import java.util.Objects;

/**
 * 把一个外部上下文来源适配为延迟暴露 AgentTool。
 */
public final class ContextSourceTool implements AgentTool {
    private final ContextSource source;
    private final ContextSourceResultCodec codec;
    private final ToolDefinition definition;
    private final ToolCatalogMetadata metadata;

    /** 创建上下文来源工具适配器。 */
    public ContextSourceTool(ContextSource source, ContextSourceResultCodec codec) {
        this.source = Objects.requireNonNull(source, "source 不能为空");
        this.codec = Objects.requireNonNull(codec, "codec 不能为空");
        ContextSourceDefinition sourceDefinition = source.definition();
        this.definition = new ToolDefinition(
                sourceDefinition.name(),
                sourceDefinition.description(),
                sourceDefinition.inputSchemaJson(),
                sourceDefinition.networkAccess()
                        ? ToolSideEffect.NETWORK_ACCESS
                        : ToolSideEffect.READ_ONLY,
                sourceDefinition.networkAccess() ? ToolRisk.HIGH : ToolRisk.LOW,
                ToolParallelism.PARALLEL_SAFE,
                ToolIdempotency.IDEMPOTENT,
                sourceDefinition.timeout()
        );
        this.metadata = new ToolCatalogMetadata(
                sourceDefinition.namespace(),
                ToolExposure.DEFERRED,
                sourceDefinition.keywords()
        );
    }

    /** 返回来源的严格工具定义。 */
    @Override
    public ToolDefinition definition() {
        return definition;
    }

    /** 返回延迟暴露元数据，避免海量 Context Source 初始占满上下文。 */
    @Override
    public ToolCatalogMetadata catalogMetadata() {
        return metadata;
    }

    /** 执行查询并把结果标记为带引用的不可信上下文。 */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        ContextSourceResult result = source.query(
                call.argumentsJson(),
                context.cancellationSignal()
        );
        return ToolResult.success(call.callId(), codec.encode(result));
    }
}
