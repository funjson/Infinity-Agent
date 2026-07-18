package dev.infinityagent.workspace.model;

import java.util.Objects;

/**
 * 描述工作区文件列表中的一个目录、普通文件或符号链接条目。
 */
public record WorkspaceFileEntry(
        String path,
        WorkspaceFileType type,
        long size
) {
    /**
     * 校验相对路径、条目类型和非负文件大小。
     */
    public WorkspaceFileEntry {
        Objects.requireNonNull(path, "path 不能为空");
        Objects.requireNonNull(type, "type 不能为空");
        if (size < 0) {
            throw new IllegalArgumentException("文件大小不能为负数");
        }
    }
}
