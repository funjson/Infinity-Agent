package dev.infinityagent.workspace.model;

import java.util.UUID;

/**
 * 根据 Agent Thread 标识解析其持久化工作区绑定。
 */
@FunctionalInterface
public interface ThreadWorkspaceResolver {
    /**
     * 解析指定 Thread 当前使用的可信工作区。
     *
     * @param threadId Agent Thread 标识
     * @return 工作区描述
     */
    WorkspaceDescriptor resolve(UUID threadId);
}
