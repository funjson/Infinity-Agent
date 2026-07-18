package dev.infinityagent.tools.repository.support;

import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;
import dev.infinityagent.workspace.git.GitReadException;
import dev.infinityagent.workspace.model.ThreadWorkspaceResolver;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import dev.infinityagent.workspace.path.WorkspaceAccessException;
import tools.jackson.databind.json.JsonMapper;

import java.util.Objects;
import java.util.function.Function;

/**
 * 汇总仓库工具共享的参数解析、工作区解析和模型可见错误映射。
 */
public final class RepositoryToolSupport {
    private final JsonMapper jsonMapper;
    private final ThreadWorkspaceResolver workspaceResolver;

    /**
     * 创建仓库工具共享支持对象。
     *
     * @param jsonMapper Jackson 3 映射器
     * @param workspaceResolver Thread 工作区解析器
     */
    public RepositoryToolSupport(
            JsonMapper jsonMapper,
            ThreadWorkspaceResolver workspaceResolver
    ) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
        this.workspaceResolver = Objects.requireNonNull(
                workspaceResolver,
                "workspaceResolver 不能为空"
        );
    }

    /**
     * 在取消检查和统一异常映射下执行一个仓库只读工具。
     *
     * @param call 模型工具调用
     * @param context 工具执行上下文
     * @param action 已解析工作区和参数后的工具逻辑
     * @return 成功结果或模型可见失败
     */
    public ToolResult execute(
            ToolCall call,
            ToolContext context,
            Function<Invocation, String> action
    ) {
        Objects.requireNonNull(call, "call 不能为空");
        Objects.requireNonNull(context, "context 不能为空");
        Objects.requireNonNull(action, "action 不能为空");
        context.cancellationSignal().throwIfCancellationRequested();
        try {
            WorkspaceDescriptor workspace = workspaceResolver.resolve(context.threadId());
            ToolArguments arguments = new ToolArguments(jsonMapper, call.argumentsJson());
            String output = action.apply(new Invocation(workspace, arguments, context));
            context.cancellationSignal().throwIfCancellationRequested();
            return ToolResult.success(call.callId(), output);
        } catch (WorkspaceAccessException denied) {
            return ToolResult.modelVisibleFailure(
                    call.callId(),
                    denied.failure().name(),
                    denied.getMessage()
            );
        } catch (GitReadException gitFailure) {
            return ToolResult.modelVisibleFailure(
                    call.callId(),
                    "GIT_READ_FAILED",
                    gitFailure.getMessage()
            );
        } catch (IllegalArgumentException invalidArguments) {
            return ToolResult.modelVisibleFailure(
                    call.callId(),
                    "INVALID_ARGUMENTS",
                    invalidArguments.getMessage()
            );
        }
    }

    /**
     * 保存一次仓库工具调用共享的工作区、参数和 Runtime 上下文。
     */
    public record Invocation(
            WorkspaceDescriptor workspace,
            ToolArguments arguments,
            ToolContext context
    ) {
        /**
         * 校验调用所需的三个对象均存在。
         */
        public Invocation {
            Objects.requireNonNull(workspace, "workspace 不能为空");
            Objects.requireNonNull(arguments, "arguments 不能为空");
            Objects.requireNonNull(context, "context 不能为空");
        }
    }
}
