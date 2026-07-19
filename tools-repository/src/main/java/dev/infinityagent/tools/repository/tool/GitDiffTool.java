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
 * 返回经过逐路径安全过滤的工作树或暂存区有界统一差异。
 */
public final class GitDiffTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "git_diff",
            "读取工作树或暂存区的统一 Git 差异。返回前逐路径过滤敏感文件，可限制到一个工作区相对路径。",
            """
            {"type":"object","properties":{
              "staged":{"type":"boolean"},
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
     * 创建 Git 差异工具。
     *
     * @param support 仓库工具共享支持
     * @param gitReadService Git 只读服务
     */
    public GitDiffTool(RepositoryToolSupport support, GitReadService gitReadService) {
        this.support = Objects.requireNonNull(support, "support 不能为空");
        this.gitReadService = Objects.requireNonNull(gitReadService, "gitReadService 不能为空");
    }

    /**
     * 返回模型可见工具定义。
     *
     * @return Git 差异工具定义
     */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /**
     * 解析暂存区和路径参数并执行固定 Git 差异查询。
     *
     * <p>path 为空不代表直接返回整仓库原始 Diff；底层服务仍会先读取 NUL 路径清单，
     * 过滤敏感路径后再生成正文。</p>
     *
     * @param call 模型工具调用
     * @param context 工具执行上下文
     * @return Git 差异或模型可见错误
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        return support.execute(call, context, invocation -> gitReadService.diff(
                invocation.workspace(),
                invocation.arguments().bool("staged", false),
                invocation.arguments().string("path", null)
        ));
    }
}
