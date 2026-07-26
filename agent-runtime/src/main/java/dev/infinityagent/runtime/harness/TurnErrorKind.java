package dev.infinityagent.runtime.harness;

/**
 * 表示一个 Turn 在所有 Runtime 重试耗尽后进入终止错误的稳定原因。
 *
 * <p>该分类对应 Codex Extension API 的 Turn Error 输入。它只区分 Goal 生命周期真正需要的
 * 两种终止语义，不携带供应商错误正文。</p>
 */
public enum TurnErrorKind {
    /** 供应商明确报告账户或项目硬使用额度已经耗尽。 */
    USAGE_LIMIT_EXCEEDED,

    /** 其他不可重试或已经耗尽 Runtime 重试的终止性 Turn 错误。 */
    TURN_ERROR
}
