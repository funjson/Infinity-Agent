package dev.infinityagent.policy.authorization;

/**
 * 定义工具动态分析后可能请求的资源权限类型。
 */
public enum PermissionKind {
    /** 读取受控 Workspace 内的文件。 */
    WORKSPACE_READ,
    /** 写入受控 Workspace 内的文件。 */
    WORKSPACE_WRITE,
    /** 在独立执行环境中启动进程。 */
    PROCESS_EXECUTION,
    /** 访问策略允许的外部网络目标。 */
    NETWORK_ACCESS,
    /** 修改数据库、代码托管平台等外部系统。 */
    EXTERNAL_SYSTEM_WRITE
}
