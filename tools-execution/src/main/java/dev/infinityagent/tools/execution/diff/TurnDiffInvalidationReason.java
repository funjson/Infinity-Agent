package dev.infinityagent.tools.execution.diff;

/**
 * 说明 Turn 级文件差异失效的确定原因。
 *
 * <p>失效后不能继续向调用方暴露旧差异，否则界面可能把不完整的文件变化误认为本轮最终结果。</p>
 */
public enum TurnDiffInvalidationReason {
    /** Worker 返回的补丁变化不是精确变化。 */
    INEXACT_PATCH_DELTA,
    /** 补丁已经派发，但没有取得能够证明最终文件状态的精确结果。 */
    PATCH_OUTCOME_NOT_EXACT,
    /** 结构化进程可能修改工作区，但当前执行协议不返回逐文件精确变化。 */
    UNTRACKED_PROCESS_WRITE
}
