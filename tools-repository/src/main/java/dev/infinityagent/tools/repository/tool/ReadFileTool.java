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
 * 读取工作区内 UTF-8 文本文件的指定行范围并返回稳定行号。
 */
public final class ReadFileTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "read_file",
            "读取工作区内文本文件的指定行范围。可在独立扫描预算内定位大文件后部行，拒绝二进制和敏感路径。",
            """
            {"type":"object","properties":{
              "path":{"type":"string","description":"相对于当前工作目录的文件路径"},
              "startLine":{"type":"integer","minimum":1},
              "endLine":{"type":"integer","minimum":1}
            },"required":["path"],"additionalProperties":false}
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
     * 创建文本文件读取工具。
     *
     * @param support 仓库工具共享支持
     * @param fileService 工作区文件服务
     */
    public ReadFileTool(RepositoryToolSupport support, WorkspaceFileService fileService) {
        this.support = Objects.requireNonNull(support, "support 不能为空");
        this.fileService = Objects.requireNonNull(fileService, "fileService 不能为空");
    }

    /**
     * 返回模型可见工具定义。
     *
     * @return 文件读取工具定义
     */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /**
     * 解析文件和行号参数，并返回带行号的有界文本。
     *
     * <p>输出字节预算与定位扫描预算分离，较大的 startLine 不会退化为仅搜索文件前缀。</p>
     *
     * @param call 模型工具调用
     * @param context 工具执行上下文
     * @return 文件内容或模型可见错误
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        return support.execute(call, context, invocation -> fileService.readFile(
                invocation.workspace(),
                invocation.arguments().requiredString("path"),
                invocation.arguments().integer("startLine", 1),
                invocation.arguments().integer("endLine", 0)
        ).render());
    }
}
