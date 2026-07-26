package dev.infinityagent.controlplane.goal;

/**
 * 表示持久化 Turn Error 与当前 Goal 的恢复对账结论。
 *
 * <p>该三态结果用于区分“最近失败与当前 Goal 无关”和“失败事实不足”。后者必须失败关闭，
 * 不能因为缺少 Goal fence 就继续长期任务。</p>
 */
public enum GoalTurnErrorReconciliation {
    /** 最近 Task 未失败，或失败绑定的是已经替换的旧 Goal，可以继续检查当前 Goal。 */
    NOT_APPLICABLE,
    /** 失败已经把对应 Goal 停止，或当前 Goal 本来就不再允许 continuation。 */
    STOPPED,
    /** 最近 Task 已失败，但缺少 ERROR Item、Goal fence 或一致的当前 Goal，禁止自动续跑。 */
    INDETERMINATE
}
