package dev.infinityagent.controlplane.workspace;

import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import dev.infinityagent.workspace.model.WorkspaceRegistry;

import java.util.Objects;

/**
 * 校验控制面收到的工作区选择，并生成可持久化逻辑引用。
 */
public final class WorkspaceBindingService {
    private final WorkspaceRegistry registry;
    private final String defaultWorkspaceId;

    /**
     * 创建工作区绑定服务。
     *
     * @param registry 工作区注册表
     * @param defaultWorkspaceId 默认工作区标识
     */
    public WorkspaceBindingService(
            WorkspaceRegistry registry,
            String defaultWorkspaceId
    ) {
        this.registry = Objects.requireNonNull(registry, "registry 不能为空");
        this.defaultWorkspaceId = Objects.requireNonNull(
                defaultWorkspaceId,
                "defaultWorkspaceId 不能为空"
        );
    }

    /**
     * 解析并规范化用户选择，确保工作目录存在且不经过符号链接。
     *
     * @param workspaceId 可选工作区标识
     * @param workingDirectory 可选相对工作目录
     * @return 可持久化工作区引用
     */
    public WorkspaceRef bind(String workspaceId, String workingDirectory) {
        String selectedId = workspaceId == null || workspaceId.isBlank()
                ? defaultWorkspaceId
                : workspaceId.trim();
        WorkspaceDescriptor descriptor = registry.resolve(selectedId, workingDirectory);
        return new WorkspaceRef(
                descriptor.workspaceId(),
                descriptor.relativeCurrentDirectory()
        );
    }
}
