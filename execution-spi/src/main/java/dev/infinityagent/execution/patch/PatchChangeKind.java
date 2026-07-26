package dev.infinityagent.execution.patch;

/**
 * 标识补丁对一个工作区路径产生的精确变化。
 */
public enum PatchChangeKind {
    /** 创建此前不存在的文件。 */
    ADD,
    /** 修改已经存在的文件。 */
    UPDATE,
    /** 删除已经存在的文件。 */
    DELETE,
    /** 把文件移动到新的工作区相对路径，并可同时修改内容。 */
    MOVE
}
