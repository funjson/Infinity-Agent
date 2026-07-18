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
 * 返回最近 Git 提交历史，并可限制到一个安全相对路径。
 */
public final class GitLogTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "git_log",
            "读取最近 Git 提交标识、作者、时间和主题，可限制到一个工作区相对路径。",
            """
            {"type":"object","properties":{
              "limit":{"type":"integer","minimum":1,"maximum":100},
              "path":{"type":"string","description":"可选工作区相对文件或目录"}
            },"additionalProperties":false}
            """.replaceAll("\\s+", ""),
            ToolSideEffect.READ_ONLY,
            ToolRisk.LOW,
            ToolParallelism.PARALLEL_SAFE,
            ToolIdempotency.IDEMPOTENT,
            Duration.ofSeconds(20)
    );

    private final RepositoryToolSupport support;
    private final GitReadService gitReadService;

    /**
     * 创建 Git 历史工具。
     *
     * @param support 仓库工具共享支持
     * @param gitReadService Git 只读服务
     */
    public GitLogTool(RepositoryToolSupport support, GitReadService gitReadService) {
        this.support = Objects.requireNonNull(support, "support 不能为空");
        this.gitReadService = Objects.requireNonNull(gitReadService, "gitReadService 不能为空");
    }

    /**
     * 返回模型可见工具定义。
     *
     * @return Git 历史工具定义
     */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /**
     * 解析提交数量和路径参数并执行固定 Git 历史查询。
     *
     * @param call 模型工具调用
     * @param context 工具执行上下文
     * @return Git 历史或模型可见错误
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        return support.execute(call, context, invocation -> gitReadService.log(
                invocation.workspace(),
                invocation.arguments().integer("limit", 20),
                invocation.arguments().string("path", null)
        ).render());
    }
}
