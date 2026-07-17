package dev.infinityagent.domain.task;

/**
 * 定义 Harness 可以执行的任务工作流类型。
 */
public enum TaskKind {
    /** 普通模型—工具—观察循环。 */
    REGULAR,
    /** 对既有变更执行代码审查的工作流。 */
    REVIEW,
    /** 对长会话上下文执行压缩的工作流。 */
    COMPACTION
}
