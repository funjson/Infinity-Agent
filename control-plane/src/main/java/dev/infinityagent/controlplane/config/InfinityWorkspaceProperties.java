package dev.infinityagent.controlplane.config;

import dev.infinityagent.workspace.config.WorkspaceLimits;
import dev.infinityagent.workspace.model.WorkspaceDefinition;
import dev.infinityagent.workspace.model.WorkspaceRegistry;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 绑定工作区注册表、项目指令回退文件名和上下文硬限制。
 *
 * @param defaultId 未显式指定时使用的工作区标识
 * @param definitions 工作区定义映射
 * @param instructionFallbackFileNames 项目指令回退文件名
 * @param limits 工作区和上下文限制
 */
@ConfigurationProperties("infinity.agent.workspace")
public record InfinityWorkspaceProperties(
        String defaultId,
        Map<String, DefinitionProperties> definitions,
        List<String> instructionFallbackFileNames,
        LimitProperties limits
) {
    /**
     * 规范化默认标识，并复制不可变工作区和回退文件名集合。
     */
    public InfinityWorkspaceProperties {
        defaultId = defaultId == null || defaultId.isBlank() ? "default" : defaultId.trim();
        definitions = definitions == null ? Map.of() : Map.copyOf(definitions);
        instructionFallbackFileNames = instructionFallbackFileNames == null
                ? List.of()
                : List.copyOf(instructionFallbackFileNames);
        limits = limits == null ? new LimitProperties(null, null, null, null, null, null,
                null, null, null, null, null, null, null) : limits;
    }

    /**
     * 创建并校验不可变工作区注册表。
     *
     * @return 工作区注册表
     */
    public WorkspaceRegistry toRegistry() {
        List<WorkspaceDefinition> values = new ArrayList<>();
        definitions.forEach((workspaceId, definition) -> values.add(
                definition.toDefinition(workspaceId)
        ));
        WorkspaceRegistry registry = new WorkspaceRegistry(values);
        if (!registry.contains(defaultId)) {
            throw new IllegalArgumentException("默认工作区未登记：" + defaultId);
        }
        return registry;
    }

    /**
     * 把可选限制覆盖转换为不可变工作区限制。
     *
     * @return 工作区限制
     */
    public WorkspaceLimits toLimits() {
        return limits.toLimits();
    }

    /**
     * 描述一个工作区根目录及其默认相对工作目录。
     *
     * @param root 可信工作区根目录
     * @param defaultWorkingDirectory 默认相对工作目录
     */
    public record DefinitionProperties(
            Path root,
            String defaultWorkingDirectory
    ) {
        /**
         * 把配置绑定结果转换为已校验工作区定义。
         *
         * @param workspaceId 映射键中的工作区标识
         * @return 工作区定义
         */
        public WorkspaceDefinition toDefinition(String workspaceId) {
            return new WorkspaceDefinition(
                    workspaceId,
                    Objects.requireNonNull(root, "工作区 root 不能为空"),
                    defaultWorkingDirectory
            );
        }
    }

    /**
     * 描述可选的工作区、文件、Git 和上下文预算覆盖。
     *
     * @param maxProjectInstructionBytes 项目指令总字节数
     * @param maxContextBytes 模型仓库上下文字节数
     * @param maxFileReadBytes 单次文件读取字节数
     * @param maxFileScanBytes 按行定位时允许扫描的文件字节数
     * @param maxFileReadLines 单次文件读取行数
     * @param maxListEntries 文件列表条目数
     * @param maxListDepth 文件列表深度
     * @param maxSearchFiles 文本搜索扫描文件数
     * @param maxSearchResults 文本搜索命中数
     * @param maxSearchFileBytes 单个搜索文件大小
     * @param maxGitOutputBytes Git 输出字节数
     * @param maxContextDiffEntries 上下文差异条目数
     * @param gitCommandTimeout Git 只读命令超时
     */
    public record LimitProperties(
            Integer maxProjectInstructionBytes,
            Integer maxContextBytes,
            Integer maxFileReadBytes,
            Long maxFileScanBytes,
            Integer maxFileReadLines,
            Integer maxListEntries,
            Integer maxListDepth,
            Integer maxSearchFiles,
            Integer maxSearchResults,
            Long maxSearchFileBytes,
            Integer maxGitOutputBytes,
            Integer maxContextDiffEntries,
            Duration gitCommandTimeout
    ) {
        /**
         * 使用系统默认值填充未配置字段并创建最终限制。
         *
         * @return 工作区限制
         */
        public WorkspaceLimits toLimits() {
            WorkspaceLimits defaults = WorkspaceLimits.defaults();
            return new WorkspaceLimits(
                    value(maxProjectInstructionBytes, defaults.maxProjectInstructionBytes()),
                    value(maxContextBytes, defaults.maxContextBytes()),
                    value(maxFileReadBytes, defaults.maxFileReadBytes()),
                    maxFileScanBytes == null
                            ? defaults.maxFileScanBytes()
                            : maxFileScanBytes,
                    value(maxFileReadLines, defaults.maxFileReadLines()),
                    value(maxListEntries, defaults.maxListEntries()),
                    value(maxListDepth, defaults.maxListDepth()),
                    value(maxSearchFiles, defaults.maxSearchFiles()),
                    value(maxSearchResults, defaults.maxSearchResults()),
                    maxSearchFileBytes == null
                            ? defaults.maxSearchFileBytes()
                            : maxSearchFileBytes,
                    value(maxGitOutputBytes, defaults.maxGitOutputBytes()),
                    value(maxContextDiffEntries, defaults.maxContextDiffEntries()),
                    gitCommandTimeout == null
                            ? defaults.gitCommandTimeout()
                            : gitCommandTimeout
            );
        }

        /**
         * 在可选整数为空时返回默认值。
         */
        private static int value(Integer configured, int defaultValue) {
            return configured == null ? defaultValue : configured;
        }
    }
}
