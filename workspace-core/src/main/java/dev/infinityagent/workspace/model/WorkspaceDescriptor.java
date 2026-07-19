package dev.infinityagent.workspace.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 保存一次 Thread 实际使用的工作区根目录和当前工作目录。
 *
 * <p>真实路径使用宿主机 {@link Path}，模型可见的相对工作目录固定使用正斜杠。</p>
 */
public record WorkspaceDescriptor(
        String workspaceId,
        Path root,
        Path currentDirectory,
        String relativeCurrentDirectory
) {
    /**
     * 校验真实路径均为绝对路径，且当前工作目录位于工作区根目录之内。
     */
    public WorkspaceDescriptor {
        workspaceId = requireText(workspaceId, "workspaceId");
        Objects.requireNonNull(root, "root 不能为空");
        Objects.requireNonNull(currentDirectory, "currentDirectory 不能为空");
        root = root.toAbsolutePath().normalize();
        currentDirectory = currentDirectory.toAbsolutePath().normalize();
        if (!currentDirectory.startsWith(root)) {
            throw new IllegalArgumentException("当前工作目录必须位于工作区根目录内");
        }
        relativeCurrentDirectory = requireText(
                relativeCurrentDirectory,
                "relativeCurrentDirectory"
        ).replace('\\', '/');
    }

    /**
     * 返回便于模型展示、但不暴露宿主机绝对路径的工作目录标签。
     *
     * @return 相对工作目录标签
     */
    public String displayDirectory() {
        return ".".equals(relativeCurrentDirectory)
                ? workspaceId + ":/"
                : workspaceId + ":/" + relativeCurrentDirectory.replace('\\', '/');
    }

    /**
     * 校验文本参数不为空并返回规范化结果。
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
