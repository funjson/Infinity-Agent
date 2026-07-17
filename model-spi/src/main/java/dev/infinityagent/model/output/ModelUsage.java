package dev.infinityagent.model.output;

/**
 * 记录一次模型调用的 Token 用量。
 */
public record ModelUsage(long inputTokens, long outputTokens) {
    /**
     * 校验输入和输出令牌数均为非负数。
     */
    public ModelUsage {
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("token counts must be non-negative");
        }
    }
    /**
     * 创建 Token 用量未知的占位对象。
     */
    public static ModelUsage unknown() {
        return new ModelUsage(0, 0);
    }
}
