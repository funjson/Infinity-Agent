package dev.infinityagent.contextsource;

/**
 * 隔离上下文来源结果与 JSON 实现。
 */
@FunctionalInterface
public interface ContextSourceResultCodec {
    /** 编码带不可信边界和来源的模型可见结果。 */
    String encode(ContextSourceResult result);
}
