package dev.infinityagent.tools.repository.tool;

import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;
import dev.infinityagent.tools.repository.support.RepositoryToolSupport;
import dev.infinityagent.workspace.git.GitReadService;

import java.time.Duration;
import java.util.Objects;

/**
 * 返回工作区 Git 头提交、分支和简短状态。
 */
public final class GitStatusTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "git_status",
            "读取当前工作区的 Git 分支、头提交和简短文件状态，不修改索引或工作树。",
            "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}",
            ToolSideEffect.READ_ONLY,
            ToolRisk.LOW,
            ToolParallelism.PARALLEL_SAFE,
            ToolIdempotency.IDEMPOTENT,
            Duration.ofSeconds(15)
    );

    private final RepositoryToolSupport support;
    private final GitReadService gitReadService;

    /**
     * 创建 Git 状态工具。
     *
     * @param support 仓库工具共享支持
     * @param gitReadService Git 只读服务
     */
    public GitStatusTool(RepositoryToolSupport support, GitReadService gitReadService) {
        this.support = Objects.requireNonNull(support, "support 不能为空");
        this.gitReadService = Objects.requireNonNull(gitReadService, "gitReadService 不能为空");
    }

    /**
     * 返回模型可见工具定义。
     *
     * @return Git 状态工具定义
     */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /**
     * 执行固定 Git 状态查询。
     *
     * @param call 模型工具调用
     * @param context 工具执行上下文
     * @return Git 状态或模型可见错误
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        return support.execute(call, context, invocation ->
                gitReadService.status(invocation.workspace()).render()
        );
    }
}
