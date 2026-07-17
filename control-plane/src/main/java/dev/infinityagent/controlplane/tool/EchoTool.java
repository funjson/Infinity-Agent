package dev.infinityagent.controlplane.tool;

import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Objects;

/**
 * 用于验证 Agent Harness 的确定性回显工具。
 */
public final class EchoTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "echo",
            "返回调用参数中的文本，不产生外部副作用。",
            """
            {"type":"object","properties":{"text":{"type":"string"}},
             "required":["text"],"additionalProperties":false}
            """.replaceAll("\\s+", ""),
            ToolSideEffect.READ_ONLY,
            ToolRisk.LOW,
            ToolParallelism.PARALLEL_SAFE,
            ToolIdempotency.IDEMPOTENT,
            Duration.ofSeconds(10)
    );

    private final JsonMapper jsonMapper;

    /**
     * 创建回显工具。
     *
     * @param jsonMapper Spring Boot 4 自动配置的 Jackson 3 JSON 映射器
     */
    public EchoTool(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
    }

    /**
     * 返回模型可见的工具定义。
     *
     * @return 回显工具定义
     */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /**
     * 解析并回显 {@code text} 参数。
     *
     * <p>模型参数属于不可信输入，因此必须先做 JSON 语法和字段类型校验。参数错误不会
     * 击穿 Agent Turn，而是转换成模型可见失败，让模型可以在下一次采样中修正调用。</p>
     *
     * @param call 工具调用
     * @param context 工具执行上下文
     * @return 成功结果或模型可见的参数错误
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        context.cancellationSignal().throwIfCancellationRequested();
        try {
            JsonNode arguments = jsonMapper.readTree(call.argumentsJson());
            JsonNode text = arguments == null ? null : arguments.get("text");

            // 字段不存在或类型错误时必须返回 Tool Result，不能抛出异常终止整个任务。
            if (text == null || !text.isTextual()) {
                return ToolResult.modelVisibleFailure(
                        call.callId(),
                        "INVALID_ARGUMENTS",
                        "text 必须是字符串"
                );
            }
            return ToolResult.success(call.callId(), text.stringValue());
        } catch (JacksonException invalidJson) {
            // Jackson 3 的解析异常只说明模型参数无效，不属于 Runtime 致命错误。
            return ToolResult.modelVisibleFailure(
                    call.callId(),
                    "INVALID_ARGUMENTS",
                    "工具参数必须是合法 JSON"
            );
        }
    }
}
