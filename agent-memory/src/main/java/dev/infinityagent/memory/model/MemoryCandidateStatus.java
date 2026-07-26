package dev.infinityagent.memory.model;

/**
 * 定义 Rollout 记忆候选的阶段一生命周期。
 */
public enum MemoryCandidateStatus {
    /** 已登记，尚未被提取执行者认领。 */ PENDING,
    /** 某个执行者持有有时限的提取租约。 */ CLAIMED,
    /** 阶段一已经产生结构化提取结果。 */ EXTRACTED,
    /** 模型明确判断该 Rollout 没有可复用记忆。 */ NO_OUTPUT,
    /** 提取达到失败上限，等待人工或后续策略处理。 */ FAILED,
    /** 阶段二已经消费该候选。 */ CONSOLIDATED
}
