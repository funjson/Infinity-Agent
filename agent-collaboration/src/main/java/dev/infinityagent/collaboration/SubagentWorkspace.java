package dev.infinityagent.collaboration;

import dev.infinityagent.domain.workspace.WorkspaceRef;

import java.util.UUID;

/**
 * 定义为子代理分配独立可写工作区的宿主适配边界。
 *
 * <p>Codex 开源 Core 暴露父子 Agent 语义，但桌面端 Worktree 供应细节未在当前固定
 * 源码中公开；该端口是明确的 Infinity 工程适配。</p>
 */
public interface SubagentWorkspace {
    /**
     * 为新子代理创建独立工作区。
     *
     * @param parentWorkspace 父 Agent 工作区
     * @param childThreadId 子代理 Thread
     * @return 子代理专属工作区
     */
    WorkspaceRef provision(WorkspaceRef parentWorkspace, UUID childThreadId);

    /**
     * 在控制面重启后恢复已经持久化子代理的逻辑工作区注册。
     *
     * <p>该操作不得创建新的 Worktree，也不得改变 Git 状态；它只把仍然存在的物理
     * Worktree 重新注册到当前进程的 {@code WorkspaceRegistry}。不存在或越界时应当
     * 明确失败，由恢复协调逻辑阻止任务在错误工作区继续运行。</p>
     *
     * @param node 已持久化子代理节点
     */
    void restore(SubagentNode node);

    /**
     * 在创建失败且子代理尚未运行时释放预留工作区。
     *
     * @param workspaceRef 待释放工作区
     */
    void releaseFailedProvision(WorkspaceRef workspaceRef);
}
