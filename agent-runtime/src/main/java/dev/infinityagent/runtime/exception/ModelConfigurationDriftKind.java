package dev.infinityagent.runtime.exception;

/**
 * 区分持久化任务模型契约与当前执行节点不兼容的原因。
 */
public enum ModelConfigurationDriftKind {
    /** V8 之前的历史任务缺少可重建的完整模型快照。 */
    LEGACY_SNAPSHOT_UNAVAILABLE,
    /** 当前节点已经删除或禁用了任务绑定的模型。 */
    MODEL_UNAVAILABLE,
    /** 当前节点为同一模型配置了不同线协议。 */
    PROTOCOL_CHANGED,
    /** 当前节点登记的函数工具、并行、严格 Schema 或推理回放能力发生变化。 */
    CAPABILITIES_CHANGED,
    /** 当前节点登记的可信基础指令与 Task 创建时冻结正文不同。 */
    BASE_INSTRUCTIONS_CHANGED,
    /** 当前节点使用的协议字段映射或线协议 Profile 发生变化。 */
    PROTOCOL_PROFILE_CHANGED,
    /** 当前节点的 Provider 路由、端点或请求超时等执行语义发生变化。 */
    PROVIDER_ROUTE_CHANGED,
    /** Task 的预算、工作区绑定或本地工具并行策略与持久化配置指纹不一致。 */
    TASK_CONFIGURATION_CHANGED
}
