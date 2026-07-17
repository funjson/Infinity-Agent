package dev.infinityagent.runtime.exception;

/**
 * 表示 Agent 循环超过允许的最大采样步骤数。
 */
public final class MaximumStepsExceededException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /**
     * 创建包含步骤预算上限的异常，用于终止失控的 Agent 循环。
     */
    public MaximumStepsExceededException(int maxSteps) {
        super("Agent exceeded maxSteps=" + maxSteps);
    }
}
