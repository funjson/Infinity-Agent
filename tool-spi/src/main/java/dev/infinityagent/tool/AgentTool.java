package dev.infinityagent.tool;

import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.exception.ToolExecutionException;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;
/**
 * 定义模型可调用工具的注册和执行契约。
 */
public interface AgentTool {

    /**
     * 返回向模型公开的不可变参数结构和执行语义。
     */
    ToolDefinition definition();

    /**
     * 在最初向模型公开该工具的同一 Step Context 中执行一次调用。
     *
     * <p>可预期失败应返回模型可见的 {@link ToolResult}，或抛出
     * {@link ToolExecutionException}；长时间运行的实现必须持续观察
     * {@link ToolContext} 中的取消信号。</p>
     *
     * @param call 模型产生的工具调用
     * @param context 工具执行上下文
     * @return 标准化工具结果
     */
    ToolResult execute(ToolCall call, ToolContext context);
}
