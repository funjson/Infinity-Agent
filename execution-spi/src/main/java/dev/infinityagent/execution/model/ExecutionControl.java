package dev.infinityagent.execution.model;

/**
 * 定义控制面对正在运行的沙箱执行可发出的控制动作。
 */
public enum ExecutionControl {
    /** 请求进程协作式中断，允许其执行清理逻辑。 */
    INTERRUPT,
    /** 在宽限期结束后强制终止整个沙箱及其进程树。 */
    TERMINATE
}
