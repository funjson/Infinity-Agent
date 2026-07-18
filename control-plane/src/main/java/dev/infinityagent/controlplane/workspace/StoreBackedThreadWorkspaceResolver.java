package dev.infinityagent.controlplane.workspace;

import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.workspace.model.ThreadWorkspaceResolver;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import dev.infinityagent.workspace.model.WorkspaceRegistry;

import java.util.Objects;
import java.util.UUID;

/**
 * 从持久化 Agent Thread 读取工作区引用，并通过注册表解析真实目录。
 */
public final class StoreBackedThreadWorkspaceResolver implements ThreadWorkspaceResolver {
    private final AgentStateStore stateStore;
    private final WorkspaceRegistry registry;

    /**
     * 创建基于状态存储的 Thread 工作区解析器。
     *
     * @param stateStore Agent 状态存储
     * @param registry 工作区注册表
     */
    public StoreBackedThreadWorkspaceResolver(
            AgentStateStore stateStore,
            WorkspaceRegistry registry
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
        this.registry = Objects.requireNonNull(registry, "registry 不能为空");
    }

    /**
     * 读取 Thread 的逻辑工作区引用并解析可信真实目录。
     *
     * @param threadId Agent Thread 标识
     * @return 工作区描述
     */
    @Override
    public WorkspaceDescriptor resolve(UUID threadId) {
        AgentThread thread = stateStore.findThread(threadId)
                .orElseThrow(() -> new IllegalArgumentException("未知 Agent Thread：" + threadId));
        return registry.resolve(
                thread.workspaceRef().workspaceId(),
                thread.workspaceRef().workingDirectory()
        );
    }
}
