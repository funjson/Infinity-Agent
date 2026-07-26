package dev.infinityagent.domain.transcript;

/**
 * 定义 Agent Harness 产生的持久化生命周期事件类型。
 *
 * <p>Item 日志比聊天记录更丰富，主要服务于客户端流式展示、事故分析和恢复诊断；
 * 真正用于重建模型输入的是独立的 Transcript。</p>
 */
public enum AgentItemType {
    /** 任务进入有界调度队列。 */ TASK_QUEUED,
    /** 任务因容量或状态冲突被拒绝。 */ TASK_REJECTED,
    /** Harness 正式启动任务。 */ TASK_STARTED,
    /** 控制面已经记录任务取消请求。 */ TASK_CANCELLATION_REQUESTED,
    /** 用户可见轮次开始。 */ TURN_STARTED,
    /** 新的模型采样步骤开始。 */ STEP_STARTED,
    /** 用户输入写入事件流。 */ USER_MESSAGE,
    /** Runtime 扩展为新 Turn 注入了不冒充用户消息的内部上下文。 */ INTERNAL_CONTEXT_ADDED,
    /** 运行中的轮次收到 Steer 输入。 */ STEER_MESSAGE,
    /** Workspace、规则或环境快照发生变化。 */ WORLD_STATE_CHANGED,
    /** 模型请求已经发出。 */ MODEL_REQUEST,
    /** 模型调用将在退避后重试。 */ MODEL_RETRY,
    /** 模型文本输出已经完成。 */ MODEL_TEXT,
    /** 模型提出了工具调用。 */ TOOL_CALL,
    /** 工具跨过派发边界。 */ TOOL_STARTED,
    /** 工具产生终态结果。 */ TOOL_RESULT,
    /** 工具因任务中断而关闭。 */ TOOL_ABORTED,
    /** 工具批次在派发前进入人工审批等待。 */ APPROVAL_REQUESTED,
    /** 人工审批决定已经持久化并恢复或终结任务。 */ APPROVAL_DECIDED,
    /** Thread 模型可见历史已经按用户轮次完成回滚。 */ HISTORY_ROLLED_BACK,
    /** 当前模型步骤完整结束。 */ STEP_COMPLETED,
    /** 轮次已经中断并写入恢复标记。 */ TURN_INTERRUPTED,
    /** 轮次正常结束。 */ TURN_COMPLETED,
    /** 失效任务开始恢复。 */ RECOVERY_STARTED,
    /** 恢复因未知非幂等副作用被阻断。 */ RECOVERY_BLOCKED,
    /** 恢复因本地容量不足暂缓。 */ RECOVERY_DEFERRED,
    /** Runtime 记录了稳定错误事件。 */ ERROR
}
