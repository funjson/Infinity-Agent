package dev.infinityagent.workspace.model;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 描述控制面登记的一个可信工作区根目录及其默认工作目录。
 *
 * <p>工作区根目录由管理员配置而不是由模型提供，因此它构成文件访问安全边界。
 * 默认工作目录属于跨平台逻辑配置，固定使用正斜杠表示。</p>
 */
public record WorkspaceDefinition(
        String workspaceId,
        Path root,
        String defaultWorkingDirectory
) {
    /**
     * 规范化并校验工作区标识、真实根目录和默认工作目录。
     */
    public WorkspaceDefinition {
        workspaceId = requireText(workspaceId, "workspaceId");
        Objects.requireNonNull(root, "root 不能为空");
        root = root.toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw new IllegalArgumentException("工作区根目录不存在或不是目录：" + root);
        }
        defaultWorkingDirectory = normalizeRelative(defaultWorkingDirectory);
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

    /**
     * 把空工作目录转换为仓库根目录，并拒绝绝对路径与父目录跳转。
     */
    private static String normalizeRelative(String value) {
        String normalized = value == null || value.isBlank() ? "." : value.trim();
        Path path = Path.of(normalized);
        if (path.isAbsolute()) {
            throw new IllegalArgumentException("默认工作目录必须是相对路径");
        }
        for (Path segment : path) {
            if ("..".equals(segment.toString())) {
                throw new IllegalArgumentException("默认工作目录不能包含父目录跳转");
            }
        }
        String result = path.normalize().toString().replace('\\', '/');
        return result.isBlank() ? "." : result;
    }
}
