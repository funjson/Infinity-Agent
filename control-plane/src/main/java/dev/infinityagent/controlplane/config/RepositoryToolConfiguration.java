package dev.infinityagent.controlplane.config;

import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tools.repository.support.RepositoryToolSupport;
import dev.infinityagent.tools.repository.tool.GitDiffTool;
import dev.infinityagent.tools.repository.tool.GitLogTool;
import dev.infinityagent.tools.repository.tool.GitStatusTool;
import dev.infinityagent.tools.repository.tool.ListFilesTool;
import dev.infinityagent.tools.repository.tool.ReadFileTool;
import dev.infinityagent.tools.repository.tool.SearchTextTool;
import dev.infinityagent.workspace.file.WorkspaceFileService;
import dev.infinityagent.workspace.git.GitReadService;
import dev.infinityagent.workspace.model.ThreadWorkspaceResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * 组装阶段四代码仓库只读工具，并保持工具实现与 Runtime 配置分离。
 */
@Configuration(proxyBeanMethods = false)
public class RepositoryToolConfiguration {

    /**
     * 创建仓库工具共享的参数解析和工作区错误映射组件。
     *
     * @param jsonMapper Jackson 3 映射器
     * @param workspaceResolver Thread 工作区解析器
     * @return 仓库工具支持对象
     */
    @Bean
    RepositoryToolSupport repositoryToolSupport(
            JsonMapper jsonMapper,
            ThreadWorkspaceResolver workspaceResolver
    ) {
        return new RepositoryToolSupport(jsonMapper, workspaceResolver);
    }

    /**
     * 注册文件列表工具。
     *
     * @param support 仓库工具共享支持
     * @param fileService 工作区文件服务
     * @return 文件列表工具
     */
    @Bean
    AgentTool listFilesTool(RepositoryToolSupport support, WorkspaceFileService fileService) {
        return new ListFilesTool(support, fileService);
    }

    /**
     * 注册文本文件读取工具。
     *
     * @param support 仓库工具共享支持
     * @param fileService 工作区文件服务
     * @return 文件读取工具
     */
    @Bean
    AgentTool readFileTool(RepositoryToolSupport support, WorkspaceFileService fileService) {
        return new ReadFileTool(support, fileService);
    }

    /**
     * 注册工作区文本搜索工具。
     *
     * @param support 仓库工具共享支持
     * @param fileService 工作区文件服务
     * @return 文本搜索工具
     */
    @Bean
    AgentTool searchTextTool(RepositoryToolSupport support, WorkspaceFileService fileService) {
        return new SearchTextTool(support, fileService);
    }

    /**
     * 注册 Git 状态工具。
     *
     * @param support 仓库工具共享支持
     * @param gitReadService Git 只读服务
     * @return Git 状态工具
     */
    @Bean
    AgentTool gitStatusTool(RepositoryToolSupport support, GitReadService gitReadService) {
        return new GitStatusTool(support, gitReadService);
    }

    /**
     * 注册 Git 差异工具。
     *
     * @param support 仓库工具共享支持
     * @param gitReadService Git 只读服务
     * @return Git 差异工具
     */
    @Bean
    AgentTool gitDiffTool(RepositoryToolSupport support, GitReadService gitReadService) {
        return new GitDiffTool(support, gitReadService);
    }

    /**
     * 注册 Git 历史工具。
     *
     * @param support 仓库工具共享支持
     * @param gitReadService Git 只读服务
     * @return Git 历史工具
     */
    @Bean
    AgentTool gitLogTool(RepositoryToolSupport support, GitReadService gitReadService) {
        return new GitLogTool(support, gitReadService);
    }
}
