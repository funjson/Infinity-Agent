
package dev.infinityagent.workspace.context;

/**
 * 枚举两个仓库上下文快照之间的分区变化类型。
 */
public enum ContextChangeKind {
    /**
     * 新快照首次出现该分区。
     */
    ADDED,
    /**
     * 分区仍然存在，但内容指纹发生变化。
     */
    MODIFIED,
    /**
     * 旧快照中的分区在新快照中已经移除。
     */
    REMOVED
}
