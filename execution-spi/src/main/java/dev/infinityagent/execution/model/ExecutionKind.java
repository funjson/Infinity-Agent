package dev.infinityagent.execution.model;

/**
 * 标识独立 Worker 能够执行的受控操作类别。
 */
public enum ExecutionKind {
    /** 使用参数数组启动一个进程，不经过宿主机 Shell 解释。 */
    PROCESS,
    /** 使用已经解析并验证的文件变化应用补丁。 */
    APPLY_PATCH
}
