package dev.infinityagent.runtime.store;

import dev.infinityagent.runtime.cancellation.ToolAbortSummary;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.task.QueuedInput;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.tool.ToolExecutionRecord;
import dev.infinityagent.domain.tool.ToolExecutionStatus;
import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.domain.workspace.WorkspaceRef;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 定义 Agent Runtime 全部持久化状态和原子状态转移的存储边界。
 */
public interface AgentStateStore {

    /**
     * 创建并持久化绑定指定工作区的 Agent Thread。
     *
     * @param threadId 会话标识
     * @param modelRef 模型引用
     * @param workspaceRef 工作区引用
     * @param now 创建时间
     * @return 新建会话
     */
    AgentThread createThread(
            UUID threadId,
            ModelRef modelRef,
            WorkspaceRef workspaceRef,
            Instant now
    );

    /**
     * 创建使用默认工作区的 Agent Thread，供兼容测试和单工作区部署使用。
     *
     * @param threadId 会话标识
     * @param modelRef 模型引用
     * @param now 创建时间
     * @return 新建会话
     */
    default AgentThread createThread(UUID threadId, ModelRef modelRef, Instant now) {
        return createThread(threadId, modelRef, WorkspaceRef.defaultRef(), now);
    }

    /**
     * 按标识查询 Agent Thread。
     */
    Optional<AgentThread> findThread(UUID threadId);

    /**
     * 更新 Thread 的持久化状态。
     */
    void updateThreadStatus(UUID threadId, ThreadStatus status, Instant now);

    /**
     * 创建并持久化新的 Agent Turn。
     */
    AgentTurn createTurn(UUID turnId, UUID threadId, String userInput, Instant now);

    /**
     * 按标识查询 Agent Turn。
     */
    Optional<AgentTurn> findTurn(UUID turnId);

    /**
     * 更新 Turn 的持久化状态。
     */
    void updateTurnStatus(UUID turnId, TurnStatus status, Instant now);

    /**
     * 插入新的持久化 Agent Task。
     */
    AgentTask insertTask(AgentTask task);

    /**
     * 按标识查询 Agent Task。
     */
    Optional<AgentTask> findTask(UUID taskId);

        /**
     * 查询指定 Thread 当前唯一的非终态任务。
     */
    Optional<AgentTask> findActiveTaskForThread(UUID threadId);

    /**
     * 保存 Agent Task 的完整状态。
     */
    void saveTask(AgentTask task);

        /**
     * 使用比较并交换语义原子更新任务状态，保证只有一个终态结果。
     */
    boolean compareAndSetTaskStatus(
            UUID taskId,
            Set<TaskStatus> expected,
            TaskStatus status,
            Instant now
    );

        /**
     * 更新任务完成的最新步骤，但不覆盖并发中断或终态。
     */
    void updateTaskProgress(UUID taskId, int lastCompletedStep, Instant now);

        /**
     * 在任务和 Thread 均可用时原子获取执行租约。
     */
    boolean tryAcquireTaskLease(UUID taskId, String owner, Instant now, Instant expiresAt);

    /**
     * 续期当前 Runtime 持有的执行租约。
     */
    boolean renewTaskLease(UUID taskId, String owner, Instant now, Instant expiresAt);

    /**
     * 释放当前 Runtime 持有的执行租约。
     */
    void releaseTaskLease(UUID taskId, String owner, Instant now);

    /**
     * 查询租约过期或缺失、需要恢复扫描的任务。
     */
    List<AgentTask> findRecoverableTasks(Instant now);

        /**
     * 原子认领一个失效任务并增加恢复尝试次数。
     */
    Optional<AgentTask> beginTaskRecovery(
            UUID taskId,
            int expectedAttempt,
            String leaseOwner,
            Instant now,
            Instant leaseExpiresAt
    );

    /**
     * 插入新的模型采样步骤。
     */
    AgentStep insertStep(AgentStep step);

    /**
     * 按标识查询模型采样步骤。
     */
    Optional<AgentStep> findStep(UUID stepId);

    /**
     * 按步骤序号查询任务的全部步骤。
     */
    List<AgentStep> listSteps(UUID taskId);

    /**
     * 保存步骤当前状态。
     */
    void saveStep(AgentStep step);

    /**
     * 把任务中尚未完成的步骤标记为中断。
     */
    void markIncompleteStepsAborted(UUID taskId, Instant now);

    /**
     * 将一次模型采样实际使用的世界状态快照绑定到持久化步骤。
     *
     * @param threadId 会话标识
     * @param turnId 轮次标识
     * @param taskId 任务标识
     * @param stepId 步骤标识
     * @param snapshot 世界状态快照
     * @param now 持久化时间
     */
    void saveWorldStateSnapshot(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            WorldStateSnapshot snapshot,
            Instant now
    );

    /**
     * 查询指定步骤实际使用的世界状态快照。
     *
     * @param stepId 步骤标识
     * @return 已持久化快照；不存在时为空
     */
    Optional<WorldStateSnapshot> findWorldStateSnapshot(UUID stepId);

    /**
     * 查询任务最近一个已完成步骤的世界状态快照。
     *
     * @param taskId 任务标识
     * @return 最近已完成快照；尚无完成步骤时为空
     */
    Optional<WorldStateSnapshot> findLatestCompletedWorldStateSnapshot(UUID taskId);

    /**
     * 按追加顺序写入 Provider 无关的模型会话条目。
     */
    TranscriptEntry appendTranscript(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            TranscriptEntryType type,
            String callId,
            String toolName,
            Boolean success,
            String content,
            Instant now
    );

        /**
     * 按持久化顺序返回 Thread 的全部模型可见历史。
     */
    List<TranscriptEntry> listThreadTranscript(UUID threadId);

        /**
     * 返回指定任务产生的会话条目，用于精确恢复未完成步骤。
     */
    List<TranscriptEntry> listTaskTranscript(UUID taskId);

    /**
     * 插入模型可见工具调用的持久化账本。
     */
    ToolExecutionRecord insertToolExecution(ToolExecutionRecord execution);

    /**
     * 按任务和调用标识查询工具账本。
     */
    Optional<ToolExecutionRecord> findToolExecution(UUID taskId, String callId);

    /**
     * 按调用顺序返回任务的全部工具账本。
     */
    List<ToolExecutionRecord> listToolExecutions(UUID taskId);

    /**
     * 保存工具执行记录。
     */
    void saveToolExecution(ToolExecutionRecord execution);

        /**
     * 仅在持久化状态符合预期时原子写入工具终态。
     */
    boolean compareAndSetToolExecution(
            UUID taskId,
            String callId,
            Set<ToolExecutionStatus> expected,
            ToolExecutionRecord replacement
    );

        /**
     * 把所有已派发但未完成的工具调用标记为 UNKNOWN。
     */
    List<ToolExecutionRecord> markRunningToolExecutionsUnknown(UUID taskId, Instant now);

        /**
     * 任务中断时按派发边界关闭全部未完成工具调用。
     */
    ToolAbortSummary closeOpenToolExecutionsForAbort(UUID taskId, Instant now);

    /**
     * 把用户输入持久化到 Thread 输入队列。
     */
    QueuedInput enqueueInput(
            UUID publicId,
            UUID threadId,
            UUID targetTurnId,
            String content,
            boolean triggerTurn,
            Instant now
    );

        /**
     * 仅当目标任务仍然活动时，原子写入 Steer 输入。
     */
    Optional<QueuedInput> tryEnqueueInputForActiveTask(
            UUID publicId,
            UUID threadId,
            UUID targetTurnId,
            UUID targetTaskId,
            String content,
            boolean triggerTurn,
            Instant now
    );

        /**
     * 按入队顺序提取并消费目标 Turn 的输入。
     */
    List<QueuedInput> drainInputs(UUID threadId, UUID turnId);

    /**
     * 判断目标 Turn 是否仍有待消费输入。
     */
    boolean hasPendingInput(UUID threadId, UUID turnId);

    /**
     * 按追加顺序写入生命周期和审计 Item。
     */
    AgentItem appendItem(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            AgentItemType type,
            String payload,
            Instant now
    );

    /**
     * 按序号返回 Thread 的全部生命周期 Item。
     */
    List<AgentItem> listItems(UUID threadId);

    /**
     * 使用存储实现支持的原子状态迁移把任务更新到指定状态。
     */
    default void markTaskStatus(UUID taskId, TaskStatus status, Instant now) {
        AgentTask task = findTask(taskId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown task: " + taskId));
    /**
     * 保存 Agent Task 的完整状态。
     */
        saveTask(task.withStatus(status, now));
    }
}
