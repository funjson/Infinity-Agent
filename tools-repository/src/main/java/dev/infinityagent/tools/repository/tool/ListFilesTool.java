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
import dev.infinityagent.workspace.file.WorkspaceFileService;

import java.time.Duration;
import java.util.Objects;

/**
 * 列出工作区目录中的文件、目录和不可跟随符号链接。
 */
public final class ListFilesTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "list_files",
            "列出工作区相对目录中的文件和子目录。结果有深度与条目上限，且不会跟随符号链接。",
            """
            {"type":"object","properties":{
              "path":{"type":"string","description":"相对于当前工作目录的目录，默认 ."},
              "maxDepth":{"type":"integer","minimum":1,"maximum":12},
              "maxEntries":{"type":"integer","minimum":1,"maximum":500}
            },"additionalProperties":false}
            """.replaceAll("\\s+", ""),
            ToolSideEffect.READ_ONLY,
            ToolRisk.LOW,
            ToolParallelism.PARALLEL_SAFE,
            ToolIdempotency.IDEMPOTENT,
            Duration.ofSeconds(20)
    );

    private final RepositoryToolSupport support;
    private final WorkspaceFileService fileService;

    /**
     * 创建文件列表工具。
     *
     * @param support 仓库工具共享支持
     * @param fileService 工作区文件服务
     */
    public ListFilesTool(RepositoryToolSupport support, WorkspaceFileService fileService) {
        this.support = Objects.requireNonNull(support, "support 不能为空");
        this.fileService = Objects.requireNonNull(fileService, "fileService 不能为空");
    }

    /**
     * 返回模型可见工具定义。
     *
     * @return 文件列表工具定义
     */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /**
     * 解析目录与预算参数，并返回排序后的有界文件列表。
     *
     * @param call 模型工具调用
     * @param context 工具执行上下文
     * @return 文件列表或模型可见错误
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        return support.execute(call, context, invocation -> fileService.listFiles(
                invocation.workspace(),
                invocation.arguments().string("path", "."),
                invocation.arguments().integer("maxDepth", 4),
                invocation.arguments().integer("maxEntries", 200)
        ).render());
    }
}
