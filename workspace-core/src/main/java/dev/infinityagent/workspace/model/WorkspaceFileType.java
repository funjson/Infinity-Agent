package dev.infinityagent.workspace.model;

/**
 * 表示工作区列表条目的文件系统类型。
 */
public enum WorkspaceFileType {
    /**
     * 普通文件。
     */
    FILE,
    /**
     * 目录。
     */
    DIRECTORY,
    /**
     * 不允许跟随的符号链接。
     */
    SYMBOLIC_LINK
}
