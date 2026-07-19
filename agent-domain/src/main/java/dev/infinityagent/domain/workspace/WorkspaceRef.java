package dev.infinityagent.domain.workspace;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 保存 Agent Thread 绑定的工作区标识和相对工作目录。
 *
 * <p>领域层只保存逻辑标识，不保存宿主机绝对路径。真实根目录由控制面工作区注册表解析。
 * {@code workingDirectory} 是跨平台协议字段，始终使用正斜杠，不随服务端操作系统变化。</p>
 */
public record WorkspaceRef(
        String workspaceId,
        String workingDirectory
) {
    /** 与 MySQL {@code agent_thread.workspace_id VARCHAR(100)} 对齐的最大长度。 */
    public static final int MAX_WORKSPACE_ID_LENGTH = 100;
    /** 与 MySQL {@code agent_thread.working_directory VARCHAR(1024)} 对齐的最大长度。 */
    public static final int MAX_WORKING_DIRECTORY_LENGTH = 1024;

    /**
     * 校验工作区标识，并规范化不包含父目录跳转的相对工作目录。
     */
    public WorkspaceRef {
        workspaceId = requireText(workspaceId, "workspaceId", MAX_WORKSPACE_ID_LENGTH);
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
        String result = path.normalize().toString().replace('\\', '/');
        String canonical = result.isBlank() ? "." : result;
        if (canonical.length() > MAX_WORKING_DIRECTORY_LENGTH) {
            throw new IllegalArgumentException(
                    "workingDirectory 长度不能超过 " + MAX_WORKING_DIRECTORY_LENGTH
            );
        }
        return canonical;
    }

    /**
     * 校验文本参数不为空并返回去除首尾空白的值。
     */
    private static String requireText(String value, String field, int maximumLength) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        if (normalized.length() > maximumLength) {
            throw new IllegalArgumentException(field + " 长度不能超过 " + maximumLength);
        }
        return normalized;
    }
}
