package dev.infinityagent.controlplane.config;

import dev.infinityagent.controlplane.context.RepositoryWorldStateProvider;
import dev.infinityagent.controlplane.goal.GoalWorldStateProvider;
import dev.infinityagent.controlplane.memory.MemoryWorldStateProvider;
import dev.infinityagent.controlplane.skills.SkillWorldStateProvider;
import dev.infinityagent.goal.service.GoalService;
import dev.infinityagent.memory.spi.MemoryStore;
import dev.infinityagent.controlplane.workspace.StoreBackedThreadWorkspaceResolver;
import dev.infinityagent.controlplane.workspace.WorkspaceBindingService;
import dev.infinityagent.runtime.step.WorldStateProvider;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.workspace.config.WorkspaceLimits;
import dev.infinityagent.workspace.context.RepositoryContextService;
import dev.infinityagent.workspace.file.BinaryFileDetector;
import dev.infinityagent.workspace.file.WorkspaceFileService;
import dev.infinityagent.workspace.git.GitReadService;
import dev.infinityagent.workspace.instruction.ProjectInstructionLoader;
import dev.infinityagent.workspace.model.ThreadWorkspaceResolver;
import dev.infinityagent.workspace.model.WorkspaceRegistry;
import dev.infinityagent.workspace.path.WorkspacePathResolver;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import dev.infinityagent.skills.service.SkillCatalog;
import dev.infinityagent.collaboration.CollaborationStore;
import dev.infinityagent.controlplane.collaboration.MailboxWorldStateProvider;

/**
 * 组装阶段四工作区注册、项目指令、文件检索和世界状态上下文。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
        InfinityWorkspaceProperties.class,
        InfinityMemoryProperties.class,
        InfinitySkillProperties.class
})
public class WorkspaceConfiguration {

    /**
     * 创建工作区与模型上下文硬限制。
     *
     * @param properties 工作区外部配置
     * @return 工作区限制
     */
    @Bean
    WorkspaceLimits workspaceLimits(InfinityWorkspaceProperties properties) {
        return properties.toLimits();
    }

    /**
     * 创建管理员登记的工作区注册表。
     *
     * @param properties 工作区外部配置
     * @return 工作区注册表
     */
    @Bean
    WorkspaceRegistry workspaceRegistry(InfinityWorkspaceProperties properties) {
        return properties.toRegistry();
    }

    /**
     * 创建拒绝越界、敏感路径和符号链接的路径解析器。
     *
     * @return 工作区路径解析器
     */
    @Bean
    WorkspacePathResolver workspacePathResolver() {
        return new WorkspacePathResolver();
    }

    /**
     * 创建严格 UTF-8 二进制文件识别器。
     *
     * @return 二进制文件识别器
     */
    @Bean
    BinaryFileDetector binaryFileDetector() {
        return new BinaryFileDetector();
    }

    /**
     * 创建项目指令加载器，并应用根到当前目录的层级规则。
     *
     * @param pathResolver 工作区路径解析器
     * @param limits 工作区限制
     * @param properties 工作区外部配置
     * @return 项目指令加载器
     */
    @Bean
    ProjectInstructionLoader projectInstructionLoader(
            WorkspacePathResolver pathResolver,
            WorkspaceLimits limits,
            InfinityWorkspaceProperties properties
    ) {
        return new ProjectInstructionLoader(
                pathResolver,
                limits,
                properties.instructionFallbackFileNames()
        );
    }

    /**
     * 创建固定参数数组的 Git 只读服务。
     *
     * @param pathResolver 工作区路径解析器
     * @param limits 工作区限制
     * @return Git 只读服务
     */
    @Bean
    GitReadService gitReadService(
            WorkspacePathResolver pathResolver,
            WorkspaceLimits limits
    ) {
        return new GitReadService(pathResolver, limits);
    }

    /**
     * 创建受二进制识别和输出预算保护的工作区文件服务。
     *
     * @param pathResolver 工作区路径解析器
     * @param binaryFileDetector 二进制文件识别器
     * @param limits 工作区限制
     * @return 工作区文件服务
     */
    @Bean
    WorkspaceFileService workspaceFileService(
            WorkspacePathResolver pathResolver,
            BinaryFileDetector binaryFileDetector,
            WorkspaceLimits limits
    ) {
        return new WorkspaceFileService(pathResolver, binaryFileDetector, limits);
    }

    /**
     * 创建仓库上下文编译服务。
     *
     * @param instructionLoader 项目指令加载器
     * @param gitReadService Git 只读服务
     * @param limits 工作区限制
     * @return 仓库上下文服务
     */
    @Bean
    RepositoryContextService repositoryContextService(
            ProjectInstructionLoader instructionLoader,
            GitReadService gitReadService,
            WorkspaceLimits limits
    ) {
        return new RepositoryContextService(instructionLoader, gitReadService, limits);
    }

    /**
     * 创建控制面 Thread 工作区绑定校验服务。
     *
     * @param registry 工作区注册表
     * @param properties 工作区外部配置
     * @return 工作区绑定服务
     */
    @Bean
    WorkspaceBindingService workspaceBindingService(
            WorkspaceRegistry registry,
            InfinityWorkspaceProperties properties
    ) {
        return new WorkspaceBindingService(registry, properties.defaultId());
    }

    /**
     * 创建从持久化 Thread 解析真实工作区的服务。
     *
     * @param stateStore Agent 状态存储
     * @param registry 工作区注册表
     * @return Thread 工作区解析器
     */
    @Bean
    ThreadWorkspaceResolver threadWorkspaceResolver(
            AgentStateStore stateStore,
            WorkspaceRegistry registry
    ) {
        return new StoreBackedThreadWorkspaceResolver(stateStore, registry);
    }

    /**
     * 创建向 Agent Runtime 提供真实仓库上下文的世界状态提供器。
     *
     * @param workspaceResolver Thread 工作区解析器
     * @param contextService 仓库上下文服务
     * @param goalService Goal 查询服务
     * @param memoryStore 长期记忆查询投影
     * @param memoryProperties 长期记忆开关与摘要预算
     * @param skillCatalogProvider 可选 Skill 元数据目录
     * @return 世界状态提供器
     */
    @Bean
    WorldStateProvider worldStateProvider(
            ThreadWorkspaceResolver workspaceResolver,
            RepositoryContextService contextService,
            GoalService goalService,
            MemoryStore memoryStore,
            InfinityMemoryProperties memoryProperties,
            ObjectProvider<SkillCatalog> skillCatalogProvider,
            ObjectProvider<CollaborationStore> collaborationStoreProvider
    ) {
        WorldStateProvider repository = new RepositoryWorldStateProvider(
                workspaceResolver,
                contextService
        );
        WorldStateProvider withMemory = memoryProperties.isEnabled()
                ? new MemoryWorldStateProvider(
                        repository,
                        memoryStore,
                        memoryProperties.getSummaryContextCharacters()
                )
                : repository;
        SkillCatalog skillCatalog = skillCatalogProvider.getIfAvailable();
        WorldStateProvider withSkills = skillCatalog == null
                ? withMemory
                : new SkillWorldStateProvider(
                        withMemory,
                        skillCatalog
                );
        // 当前 Goal 是显式、实时状态，优先级高于历史记忆和 Skill 元数据。
        WorldStateProvider withGoal = new GoalWorldStateProvider(withSkills, goalService);
        CollaborationStore collaborationStore = collaborationStoreProvider.getIfAvailable();
        return collaborationStore == null
                ? withGoal
                : new MailboxWorldStateProvider(withGoal, collaborationStore);
    }
}
