package dev.infinityagent.execution.model;

import dev.infinityagent.execution.sandbox.SandboxProfile;

import java.time.Duration;

/**
 * 定义能够发送给独立 Worker 的执行请求公共字段。
 */
public interface ExecutionRequest {
    /** @return 稳定执行及 Agent 关联标识 */
    ExecutionIdentity identity();

    /** @return 执行类别 */
    ExecutionKind kind();

    /** @return 由管理员登记的逻辑工作区标识 */
    String workspaceId();

    /** @return 相对工作目录，不包含宿主机绝对路径 */
    String workingDirectory();

    /** @return 不可由模型提升的沙箱配置 */
    SandboxProfile sandboxProfile();

    /** @return 执行硬超时 */
    Duration timeout();
}
