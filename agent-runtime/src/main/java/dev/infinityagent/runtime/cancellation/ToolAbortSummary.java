package dev.infinityagent.runtime.cancellation;

/**
 * 统计任务中断时派发前取消和派发后未知的工具数量。
 */
public record ToolAbortSummary(int abortedBeforeDispatch, int unknownAfterDispatch) {
    /**
     * 校验派发前取消数和派发后未知数均为非负数。
     */
    public ToolAbortSummary {
        if (abortedBeforeDispatch < 0 || unknownAfterDispatch < 0) {
            throw new IllegalArgumentException("tool abort counts must be non-negative");
        }
    }
    /**
     * 创建不包含任何统计值的空对象。
     */
    public static ToolAbortSummary empty() {
        return new ToolAbortSummary(0, 0);
    }
}
