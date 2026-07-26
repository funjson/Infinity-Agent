package dev.infinityagent.tool.definition;

/**
 * 定义工具被允许产生的最高副作用等级。
 */
public enum ToolSideEffect {
    /** 只读取数据，不修改任何状态。 */ READ_ONLY,
    /** 修改 Agent 自身持久化状态，例如 Goal 或 Plan，不直接修改 Workspace 或外部系统。 */
    RUNTIME_STATE_WRITE,
    /** 修改当前受控 Workspace 内的文件。 */ WORKSPACE_WRITE,
    /** 启动编译、测试或其他受控进程。 */ PROCESS_EXECUTION,
    /** 访问受策略限制的外部网络。 */ NETWORK_ACCESS,
    /** 修改 GitHub、数据库或其他外部系统。 */ EXTERNAL_SYSTEM_WRITE
}
