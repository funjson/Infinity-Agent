package dev.infinityagent.execution.sandbox;

/**
 * 定义沙箱出站网络能力。
 */
public enum NetworkPolicy {
    /** 完全关闭网络，是模型生成代码和命令的默认策略。 */
    NONE,
    /** 通过部署侧受控代理访问显式白名单；Worker 不直接解释域名列表。 */
    ALLOWLIST_PROXY
}
