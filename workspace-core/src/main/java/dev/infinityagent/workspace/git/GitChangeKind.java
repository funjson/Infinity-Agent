
package dev.infinityagent.workspace.git;

/**
 * 枚举 Git 简短状态中的文件变化类型。
 */
public enum GitChangeKind {
    /**
     * 新增文件。
     */
    ADDED,
    /**
     * 已修改文件。
     */
    MODIFIED,
    /**
     * 已删除文件。
     */
    DELETED,
    /**
     * 已重命名或复制文件。
     */
    RENAMED,
    /**
     * 未跟踪文件。
     */
    UNTRACKED,
    /**
     * 存在合并冲突。
     */
    CONFLICTED,
    /**
     * 供应商返回了当前版本未识别的状态组合。
     */
    OTHER
}
