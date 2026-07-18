package dev.infinityagent.domain.workspace;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 保存 Agent Thread 绑定的工作区标识和相对工作目录。
 *
 * <p>领域层只保存逻辑标识，不保存宿主机绝对路径。真实根目录由控制面工作区注册表解析。</p>
 */
public record WorkspaceRef(
        String workspaceId,
        String workingDirectory
) {
    /**
     * 校验工作区标识，并规范化不包含父目录跳转的相对工作目录。
     */
    public WorkspaceRef {
        workspaceId = requireText(workspaceId, "workspaceId");
        workingDirectory = normalizeWorkingDirectory(workingDirectory);
    }

    /**
     * 返回兼容旧测试和单工作区部署的默认绑定。
     *
     * @return 默认工作区引用
     */
    public static WorkspaceRef defaultRef() {
        return new WorkspaceRef("default", ".");
    }

    /**
     * 规范化工作目录并拒绝绝对路径和父目录跳转。
     */
    private static String normalizeWorkingDirectory(String value) {
        String normalized = value == null || value.isBlank() ? "." : value.trim();
        Path path = Path.of(normalized);
        if (path.isAbsolute()) {
            throw new IllegalArgumentException("workingDirectory 必须是相对路径");
        }
        for (Path segment : path) {
            if ("..".equals(segment.toString())) {
                throw new IllegalArgumentException("workingDirectory 不能包含父目录跳转");
            }
        }
        String result = path.normalize().toString();
        return result.isBlank() ? "." : result;
    }

    /**
     * 校验文本参数不为空并返回去除首尾空白的值。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
