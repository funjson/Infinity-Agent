package dev.infinityagent.tools.repository;

import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;
import dev.infinityagent.tools.repository.tool.GitDiffTool;
import dev.infinityagent.tools.repository.tool.GitLogTool;
import dev.infinityagent.tools.repository.tool.GitStatusTool;
import dev.infinityagent.tools.repository.tool.ListFilesTool;
import dev.infinityagent.tools.repository.tool.ReadFileTool;
import dev.infinityagent.tools.repository.tool.SearchTextTool;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 验证阶段四六个仓库工具的名称、安全副作用、并行性和幂等性契约。
 */
public final class RepositoryToolContractAcceptanceMain {
    private RepositoryToolContractAcceptanceMain() {
    }

    public static void main(String[] args) throws Exception {
        List<ToolDefinition> definitions = List.of(
                definition(ListFilesTool.class),
                definition(ReadFileTool.class),
                definition(SearchTextTool.class),
                definition(GitStatusTool.class),
                definition(GitDiffTool.class),
                definition(GitLogTool.class)
        );
        Set<String> names = definitions.stream()
                .map(ToolDefinition::name)
                .collect(Collectors.toSet());
        checkEquals(
                Set.of("list_files", "read_file", "search_text", "git_status", "git_diff", "git_log"),
                names,
                "仓库工具名称集合"
        );
        checkEquals(6, names.size(), "工具名称必须唯一");
        for (ToolDefinition definition : definitions) {
            checkEquals(ToolSideEffect.READ_ONLY, definition.sideEffect(), definition.name() + " 副作用");
            checkEquals(ToolRisk.LOW, definition.defaultRisk(), definition.name() + " 风险");
            checkEquals(ToolParallelism.PARALLEL_SAFE, definition.parallelism(), definition.name() + " 并行性");
            checkEquals(ToolIdempotency.IDEMPOTENT, definition.idempotency(), definition.name() + " 幂等性");
            check(definition.timeout().compareTo(Duration.ZERO) > 0, definition.name() + " 缺少超时");
            check(definition.inputSchemaJson().contains("\"type\":\"object\""), definition.name() + " 缺少对象结构");
        }
        System.out.println("S4 REPOSITORY TOOL 验收通过：6 个工具契约");
    }

    private static ToolDefinition definition(Class<?> toolClass) throws Exception {
        Field field = toolClass.getDeclaredField("DEFINITION");
        field.setAccessible(true);
        return (ToolDefinition) field.get(null);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void checkEquals(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + " expected=" + expected + " actual=" + actual);
        }
    }
}
