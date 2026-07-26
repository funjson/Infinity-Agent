package dev.infinityagent.policy;

/**
 * 定义工具授权引擎是否可以向用户发起审批。
 *
 * <p>该枚举对应 Codex 公开配置中的主要审批语义。审批模式只影响是否询问用户，
 * 不改变 Sandbox 的技术能力边界。</p>
 */
public enum ApprovalMode {
    /** 仅自动允许低风险只读操作，其他操作进入审批。 */
    UNTRUSTED,
    /** 允许工具在受控 Sandbox 内执行，仅在动态分析要求时进入审批。 */
    ON_REQUEST,
    /** 永不询问用户；需要审批的操作直接拒绝。 */
    NEVER
}
