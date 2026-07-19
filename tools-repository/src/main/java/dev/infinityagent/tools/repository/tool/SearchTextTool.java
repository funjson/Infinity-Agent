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
import dev.infinityagent.workspace.file.TextSearchRequest;
import dev.infinityagent.workspace.file.WorkspaceFileService;

import java.time.Duration;
import java.util.Objects;

/**
 * 在工作区 UTF-8 文本文件中搜索普通文本或 RE2 安全正则表达式。
 */
public final class SearchTextTool implements AgentTool {
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "search_text",
            "在工作区文本文件中搜索内容，返回文件路径、行号和有界行文本。正则采用线性时间 RE2 语义。",
            """
            {"type":"object","properties":{
              "query":{"type":"string"},
              "path":{"type":"string","description":"相对于当前工作目录的搜索目录，默认 ."},
              "caseSensitive":{"type":"boolean"},
              "regex":{"type":"boolean","description":"启用线性时间 RE2 语法；不支持反向引用和环视"},
              "maxResults":{"type":"integer","minimum":1,"maximum":100}
            },"required":["query"],"additionalProperties":false}
            """.replaceAll("\\s+", ""),
            ToolSideEffect.READ_ONLY,
            ToolRisk.LOW,
            ToolParallelism.PARALLEL_SAFE,
            ToolIdempotency.IDEMPOTENT,
            Duration.ofSeconds(30)
    );

    private final RepositoryToolSupport support;
    private final WorkspaceFileService fileService;

    /**
     * 创建工作区文本搜索工具。
     *
     * @param support 仓库工具共享支持
     * @param fileService 工作区文件服务
     */
    public SearchTextTool(RepositoryToolSupport support, WorkspaceFileService fileService) {
        this.support = Objects.requireNonNull(support, "support 不能为空");
        this.fileService = Objects.requireNonNull(fileService, "fileService 不能为空");
    }

    /**
     * 返回模型可见工具定义。
     *
     * @return 文本搜索工具定义
     */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /**
     * 解析搜索参数并在文件边界之间执行协作式取消检查。
     *
     * @param call 模型工具调用
     * @param context 工具执行上下文
     * @return 搜索命中或模型可见错误
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        return support.execute(call, context, invocation -> fileService.searchText(
                invocation.workspace(),
                new TextSearchRequest(
                        invocation.arguments().requiredString("query"),
                        invocation.arguments().string("path", "."),
                        invocation.arguments().bool("caseSensitive", false),
                        invocation.arguments().bool("regex", false),
                        invocation.arguments().integer("maxResults", 50)
                ),
                invocation.context().cancellationSignal()::throwIfCancellationRequested
        ).render());
    }
}
