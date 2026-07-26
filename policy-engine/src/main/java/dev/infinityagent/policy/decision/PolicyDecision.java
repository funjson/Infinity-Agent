package dev.infinityagent.policy.decision;

/**
 * 表示策略引擎对尚未派发的工具调用作出的封闭授权结果。
 */
public sealed interface PolicyDecision permits AllowDecision, DenyDecision, AskDecision {
    /**
     * 返回稳定的机器可读原因码，供事件和指标使用。
     *
     * @return 不包含用户输入或资源正文的原因码
     */
    String reasonCode();
}
