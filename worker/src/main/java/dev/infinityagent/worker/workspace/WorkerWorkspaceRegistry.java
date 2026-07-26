package dev.infinityagent.worker.workspace;

import dev.infinityagent.execution.ExecutionGatewayException;
import dev.infinityagent.execution.model.ExecutionFailureKind;
import dev.infinityagent.sandbox.docker.DockerWorkspaceResolver;
import dev.infinityagent.worker.config.WorkerProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 保存 Worker 管理员登记的逻辑工作区与真实根目录映射。
 */
public final class WorkerWorkspaceRegistry implements DockerWorkspaceResolver {
    private final Map<String, Path> roots;

    /**
     * 启动时解析并固定所有工作区真实路径。
     *
     * @param configuredWorkspaces 工作区配置
     */
    public WorkerWorkspaceRegistry(Map<String, WorkerProperties.Workspace> configuredWorkspaces) {
        Objects.requireNonNull(configuredWorkspaces, "configuredWorkspaces 不能为空");
        Map<String, Path> resolved = new LinkedHashMap<>();
        configuredWorkspaces.forEach((workspaceId, workspace) -> {
            try {
                Path root = Path.of(workspace.root()).toRealPath();
                if (!Files.isDirectory(root)) {
                    throw new IllegalArgumentException("工作区根目录不是目录：" + workspaceId);
                }
                resolved.put(requireText(workspaceId), root);
            } catch (IOException failure) {
                throw new IllegalArgumentException("工作区根目录不可用：" + workspaceId, failure);
            }
        });
        roots = Map.copyOf(resolved);
    }

    /**
     * 根据逻辑 ID 返回真实根目录，未知 ID 不回显主机目录。
     */
    @Override
    public Path resolveRoot(String workspaceId) {
        Path root = roots.get(workspaceId);
        if (root == null) {
            throw new ExecutionGatewayException(
                    ExecutionFailureKind.UNKNOWN_WORKSPACE,
                    "UNKNOWN_WORKSPACE",
                    "Worker 未登记逻辑工作区"
            );
        }
        return root;
    }

    /** 返回登记的逻辑工作区数量，用于安全健康检查。 */
    public int size() {
        return roots.size();
    }

    /** 校验工作区标识。 */
    private static String requireText(String value) {
        Objects.requireNonNull(value, "workspaceId 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("workspaceId 不能为空白");
        }
        return normalized;
    }
}
