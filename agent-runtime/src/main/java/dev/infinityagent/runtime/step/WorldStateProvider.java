package dev.infinityagent.runtime.step;

/**
 * 定义工作区、规则和环境世界状态的快照来源。
 */
@FunctionalInterface
public interface WorldStateProvider {
    /**
     * 捕获当前调用所需的不可变快照。
     */
    WorldStateSnapshot capture(TurnContextSnapshot turnContext);

    /**
     * 创建始终返回固定工作区版本和稳定哈希的世界状态提供器。
     */
    static WorldStateProvider fixed(String workspaceRevision) {
        WorldStateSnapshot snapshot = WorldStateSnapshot.stable(workspaceRevision);
        return ignored -> snapshot;
    }
}
