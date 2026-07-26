package dev.infinityagent.model.exception;

/**
 * 定义 Runtime 用于重试和终止决策的模型异常分类。
 */
public enum ModelErrorKind {
    /** 网络断开、连接重置等可重试传输错误。 */ RETRYABLE_TRANSPORT,
    /** 请求受到速率限制，可根据重试时间退避。 */ RATE_LIMIT,
    /** 供应商通过结构化错误码明确表示账户或项目的硬使用额度已经耗尽。 */ USAGE_LIMIT_EXCEEDED,
    /** 模型上下文窗口已满，需要压缩或新窗口。 */ CONTEXT_WINDOW_EXCEEDED,
    /** API Key、项目权限或签名无效。 */ AUTHENTICATION,
    /** 请求结构或参数不合法。 */ INVALID_REQUEST,
    /** 当前模型或协议不支持所需能力。 */ UNSUPPORTED_CAPABILITY,
    /** 不满足自动恢复条件的致命错误。 */ FATAL
}
