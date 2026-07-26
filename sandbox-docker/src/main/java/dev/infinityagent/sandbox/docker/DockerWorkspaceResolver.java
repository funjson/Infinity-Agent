package dev.infinityagent.sandbox.docker;

import java.nio.file.Path;

/**
 * 把逻辑 Workspace ID 解析为仅 Worker 可见的可信宿主机根目录。
 */
@FunctionalInterface
public interface DockerWorkspaceResolver {
    /**
     * 解析管理员登记的工作区根目录。
     *
     * @param workspaceId 逻辑工作区标识
     * @return 可信宿主机根目录
     */
    Path resolveRoot(String workspaceId);
}
