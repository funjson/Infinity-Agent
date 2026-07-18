package dev.infinityagent.controlplane.context;

import dev.infinityagent.runtime.step.TurnContextSnapshot;
import dev.infinityagent.runtime.step.WorldStateProvider;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.workspace.context.RepositoryContextService;
import dev.infinityagent.workspace.context.RepositoryContextSnapshot;
import dev.infinityagent.workspace.model.ThreadWorkspaceResolver;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;

import java.util.Objects;

/**
 * 把仓库上下文快照转换为 Agent Runtime 使用的世界状态快照。
 */
public final class RepositoryWorldStateProvider implements WorldStateProvider {
    private final ThreadWorkspaceResolver workspaceResolver;
    private final RepositoryContextService contextService;

    /**
     * 创建仓库世界状态提供器。
     *
     * @param workspaceResolver Thread 工作区解析器
     * @param contextService 仓库上下文服务
     */
    public RepositoryWorldStateProvider(
            ThreadWorkspaceResolver workspaceResolver,
            RepositoryContextService contextService
    ) {
        this.workspaceResolver = Objects.requireNonNull(
                workspaceResolver,
                "workspaceResolver 不能为空"
        );
        this.contextService = Objects.requireNonNull(contextService, "contextService 不能为空");
    }

    /**
     * 捕获当前 Thread 的项目指令、Git 差异和安全环境上下文。
     *
     * @param turnContext Turn 上下文快照
     * @return Runtime 世界状态快照
     */
    @Override
    public WorldStateSnapshot capture(TurnContextSnapshot turnContext) {
        WorkspaceDescriptor workspace = workspaceResolver.resolve(turnContext.threadId());
        RepositoryContextSnapshot snapshot = contextService.capture(workspace);
        return WorldStateSnapshot.create(
                snapshot.workspaceRevision(),
                snapshot.sections().stream()
                        .map(section -> new WorldStateSectionSnapshot(
                                section.sectionId(),
                                section.comparisonState(),
                                section.modelContext(),
                                section.hash()
                        ))
                        .toList()
        );
    }
}
