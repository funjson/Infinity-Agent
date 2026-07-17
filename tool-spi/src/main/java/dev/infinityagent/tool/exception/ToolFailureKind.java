package dev.infinityagent.tool.exception;

/**
 * 定义工具异常对模型循环和任务生命周期的影响。
 */
public enum ToolFailureKind {
    /** 普通工具错误，应转换为观察结果并允许模型修正。 */ MODEL_VISIBLE,
    /** Runtime 不变量被破坏，任务必须失败。 */ FATAL,
    /** 工具观察到任务取消并主动退出。 */ CANCELLED,
    /** 工具执行前发现 Step Context 或 Workspace 已漂移。 */ STALE_CONTEXT
}
