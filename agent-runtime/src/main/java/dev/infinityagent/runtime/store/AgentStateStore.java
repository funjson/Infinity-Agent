package dev.infinityagent.runtime.store;

import dev.infinityagent.compaction.spi.CompactionStore;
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
import dev.infinityagent.domain.tool.ToolExecutionRecord;
import dev.infinityagent.domain.tool.ToolExecutionStatus;
import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.domain.tenant.TenantRef;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 定义 Agent Runtime 全部持久化状态和原子状态转移的存储边界。
 */
public interface AgentStateStore extends CompactionStore {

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
            TenantRef tenantRef,
            ModelRef modelRef,
            WorkspaceRef workspaceRef,
            Instant now
    );

    /**
     * 创建使用默认租户并绑定指定工作区的 Agent Thread。
     *
     * @param threadId 会话标识
     * @param modelRef 模型引用
     * @param workspaceRef 工作区引用
     * @param now 创建时间
     * @return 新建会话
     */
    default AgentThread createThread(
            UUID threadId,
            ModelRef modelRef,
            WorkspaceRef workspaceRef,
            Instant now
    ) {
        return createThread(threadId, TenantRef.defaultRef(), modelRef, workspaceRef, now);
    }

    /**
     * 创建使用默认工作区的 Agent Thread，供兼容测试和单工作区部署使用。
     *
     * @param threadId 会话标识
     * @param modelRef 模型引用
     * @param now 创建时间
     * @return 新建会话
     */
    default AgentThread createThread(UUID threadId, ModelRef modelRef, Instant now) {
        return createThread(
                threadId,
                TenantRef.defaultRef(),
                modelRef,
                WorkspaceRef.defaultRef(),
                now
        );
    }

    /**
     * 按标识查询 Agent Thread。
     */
    Optional<AgentThread> findThread(UUID threadId);

    /**
     * 按最近更新时间倒序返回指定租户的有界 Thread 列表。
     *
     * <p>该查询供 App Server 和管理界面发现会话使用，不参与 Runtime 状态裁决。实现必须在存储层
     * 应用租户条件，不能先读取全部 Thread 再在进程内过滤。</p>
     *
     * @param tenantRef 已认证租户
     * @param limit 最大返回数量
     * @return 最近 Thread
     */
    List<AgentThread> listThreads(TenantRef tenantRef, int limit);

    /**
     * 按标识查询 Agent Turn。
     */
    Optional<AgentTurn> findTurn(UUID turnId);

    /**
     * 按 sequence 升序返回 Thread 最近的有界 Turn 集合。
     *
     * @param threadId Thread 标识
     * @param limit 最大返回数量
     * @return 最近 Turn，保持会话阅读顺序
     */
    List<AgentTurn> listTurns(UUID threadId, int limit);

    /**
     * 在 Thread 行锁保护下原子创建唯一活动 Turn、Task 和初始历史。
     *
     * @param creation 活动任务创建命令
     * @return 已进入排队状态的持久化任务
     * @throws ActiveTaskConflictException Thread 活动任务槽位已由并发提交占用时抛出
     */
    AgentTask createActiveTask(ActiveTaskCreation creation);

    /**
     * 按标识查询 Agent Task。
     */
    Optional<AgentTask> findTask(UUID taskId);

    /**
     * 查询指定 Thread 最后创建的 Task，无论该任务是否已经进入终态。
     *
     * <p>该查询用于进程重启后的生命周期对账。实现必须使用稳定的创建顺序和 Task ID
     * 作为并列排序条件，不能退化成只查询当前活动任务。</p>
     *
     * @param threadId Thread 标识
     * @return 最近 Task；Thread 尚未产生 Task 时为空
     */
    Optional<AgentTask> findLatestTaskForThread(UUID threadId);

    /**
     * 查询指定 Thread 当前唯一的非终态任务。
     */
    Optional<AgentTask> findActiveTaskForThread(UUID threadId);

    /**
     * 使用 task attempt 作为 fencing token 原子迁移任务状态。
     *
     * @param taskId 任务标识
     * @param expectedTaskAttempt 调用者持有的任务尝试次数
     * @param expected 可接受的当前状态
     * @param status 目标状态
     * @param now 更新时间
     * @return attempt 与状态均匹配且写入成功时返回 {@code true}
     */
    boolean compareAndSetTaskStatus(
            UUID taskId,
            int expectedTaskAttempt,
            Set<TaskStatus> expected,
            TaskStatus status,
            Instant now
    );

    /**
     * 原子记录任务中断请求，保证状态迁移与取消审计事实不可分离。
     *
     * <p>相同 task attempt 的重复调用必须保持幂等，只保留首次请求写入的
     * {@code TASK_CANCELLATION_REQUESTED} Item。旧 attempt 或终态任务返回竞争失败，
     * 不允许旧执行者补写中断事实。</p>
     *
     * @param request 带 attempt fencing 的中断请求命令
     * @return 首次请求、重复请求或失去裁决权
     */
    TaskInterruptionOutcome requestTaskInterruption(TaskInterruptionRequest request);

    /**
     * 原子获取 SessionTask 启动权，并同步推进 Turn、Thread 与启动事件。
     */
    boolean startTaskAttempt(
            UUID taskId,
            int expectedTaskAttempt,
            Set<TaskStatus> expectedStatuses,
            ItemWrite taskStartedItem,
            ItemWrite turnStartedItem,
            Instant now
    );

    /**
     * 使用 task attempt 校验原子完成 Step、推进任务进度并追加完成事件。
     */
    boolean completeStep(
            AgentStep completedStep,
            int expectedTaskAttempt,
            ItemWrite completedItem,
            Instant now
    );

    /**
     * 原子提交一批工具观察结果并完成对应 Step。
     *
     * <p>实现必须保证结果按传入顺序追加、同一 Step/Call 只产生一条工具结果，并在同一
     * 事务内推进 {@code lastCompletedStep} 与追加 Step 完成事件。重复执行相同批次应保持
     * 幂等，旧 Task attempt 不得补写历史。</p>
     *
     * @param batch 工具结果与 Step 完成聚合命令
     * @return 本次提交成功或已经以相同事实完成时返回 {@code true}
     */
    boolean commitToolObservationBatch(ToolObservationBatch batch);

    /**
     * 原子完成 {@code FINAL_READY} Step，并在同一 Thread 一致性边界内裁决成功或继续 Steer。
     *
     * <p>即使存在晚到输入，Step 和 {@code lastCompletedStep} 也必须提交；区别只在于 Task、
     * Turn 与 Thread 是否进入终态。这样 Runtime 不会暴露“Step 已完成、聚合尚未收口”的
     * 跨事务崩溃窗口。</p>
     *
     * @param finalization 最终响应原子收口命令
     * @return 已完成聚合、需要继续采样或失去 attempt 写入权
     */
    TaskFinalizationOutcome finalizeFinalResponse(FinalResponseFinalization finalization);

    /** 使用 task attempt fencing 尝试获得执行租约。 */
    boolean tryAcquireTaskLease(
            UUID taskId,
            int expectedTaskAttempt,
            String owner,
            Instant now,
            Instant expiresAt
    );

    /** 仅为指定 task attempt 续期租约。 */
    boolean renewTaskLease(
            UUID taskId,
            int expectedTaskAttempt,
            String owner,
            Instant now,
            Instant expiresAt
    );

    /** 仅释放指定 task attempt 的执行租约。 */
    void releaseTaskLease(UUID taskId, int expectedTaskAttempt, String owner, Instant now);

    /**
     * 查询租约过期或缺失、需要恢复扫描的任务。
     */
    List<AgentTask> findRecoverableTasks(Instant now);

    /**
     * 原子认领失效任务、增加 attempt，并接管整个活动任务聚合。
     *
     * <p>同一个持久化边界必须完成 Task/Step/Tool 的 attempt 接管、遗留
     * {@code RUNNING} 工具转 {@code UNKNOWN}、Turn 与 Thread 进入
     * {@code RECOVERING}，以及 {@code RECOVERY_STARTED} Item 追加。这样进程崩溃后
     * 不会暴露“Task 已接管但父聚合和审计事件仍停留在旧状态”的中间事实。</p>
     *
     * @param taskId 待恢复任务标识
     * @param expectedAttempt 恢复扫描读取到的旧 task attempt
     * @param leaseOwner 新 Lease Owner
     * @param now 恢复认领时间
     * @param leaseExpiresAt 新租约失效时间
     * @param recoveryStartedItem 恢复认领成功时必须同时追加的生命周期事件
     * @return 成功接管后的任务；候选已经被其他执行器接管时为空
     */
    Optional<AgentTask> beginTaskRecovery(
            UUID taskId,
            int expectedAttempt,
            String leaseOwner,
            Instant now,
            Instant leaseExpiresAt,
            ItemWrite recoveryStartedItem
    );

    /**
     * 原子持久化模型采样 Step、不可变世界状态和上下文变化历史。
     */
    boolean prepareModelStep(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            int expectedTaskAttempt,
            ModelStepPreparation preparation
    );

    /**
     * 按标识查询模型采样步骤。
     */
    Optional<AgentStep> findStep(UUID stepId);

    /**
     * 按步骤序号查询任务的全部步骤。
     */
    List<AgentStep> listSteps(UUID taskId);

    /**
     * 使用当前 task attempt 作为 fencing token 更新指定 Step。
     */
    boolean saveStep(AgentStep step, int expectedTaskAttempt);

    /**
     * 在同一事务中完整提交模型输出批次，并把 Step 移入工具派发状态。
     */
    boolean persistModelOutputBatch(ModelOutputBatch batch);

    /**
     * 原子提交非正常模型响应的安全完成项，并同步终结 Step、Task、Turn 与 Thread。
     *
     * <p>实现必须使用 task attempt 和 Step 状态作为 fencing 条件；返回 FINALIZED 后
     * 恢复扫描不得再次采样该任务。</p>
     *
     * @param finalization 模型响应失败聚合命令
     * @return 原子终结裁决
     */
    TaskFinalizationOutcome finalizeModelResponseFailure(
            ModelResponseFailureFinalization finalization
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
     * 在 task attempt 仍匹配时追加模型可见历史；失去 fencing 权限时拒绝写入。
     */
    Optional<TranscriptEntry> appendTranscript(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            int expectedTaskAttempt,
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
     * 仅在持久化状态符合预期时原子写入工具终态。
     */
    boolean compareAndSetToolExecution(
            UUID taskId,
            String callId,
            Set<ToolExecutionStatus> expected,
            ToolExecutionRecord replacement
    );

    /**
     * 任务中断时按派发边界关闭全部未完成工具调用。
     */
    ToolAbortSummary closeOpenToolExecutionsForAbort(UUID taskId, Instant now);

    /**
     * 仅当目标任务仍然活动时，原子写入 Steer 输入。
     */
    Optional<QueuedInput> tryEnqueueInputForActiveTask(
            UUID publicId,
            UUID threadId,
            UUID targetTurnId,
            UUID targetTaskId,
            dev.infinityagent.domain.turn.TurnInputKind inputKind,
            String content,
            boolean triggerTurn,
            Instant now
    );

    /**
     * 兼容公开用户 Steer 的便捷入口，默认把输入标记为真实用户来源。
     */
    default Optional<QueuedInput> tryEnqueueInputForActiveTask(
            UUID publicId,
            UUID threadId,
            UUID targetTurnId,
            UUID targetTaskId,
            String content,
            boolean triggerTurn,
            Instant now
    ) {
        return tryEnqueueInputForActiveTask(
                publicId,
                threadId,
                targetTurnId,
                targetTaskId,
                dev.infinityagent.domain.turn.TurnInputKind.USER,
                content,
                triggerTurn,
                now
        );
    }

    /**
     * 在一个事务中认领待处理输入、追加 USER Transcript 与 STEER Item，并确认 APPLIED。
     */
    List<QueuedInput> applyPendingInputs(
            UUID threadId,
            UUID turnId,
            UUID taskId,
            int expectedTaskAttempt,
            Instant now
    );

    /**
     * 判断目标 Turn 是否仍有待消费输入。
     */
    boolean hasPendingInput(UUID threadId, UUID turnId);

    /**
     * 在 task attempt 仍匹配时追加生命周期事件；失去 fencing 权限时拒绝写入。
     */
    Optional<AgentItem> appendItem(
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            int expectedTaskAttempt,
            AgentItemType type,
            String payload,
            Instant now
    );

    /**
     * 在 Thread Active Turn 边界内原子收口 Task、Turn、Thread 与终态历史。
     */
    TaskFinalizationOutcome finalizeTask(TaskFinalization finalization);

    /**
     * 按序号返回 Thread 的全部生命周期 Item。
     */
    List<AgentItem> listItems(UUID threadId);

    /**
     * 按客户端安全事件序号读取排他游标之后的有界 Item 页面。
     *
     * @param threadId Thread 标识
     * @param afterExclusive 排他事件游标；初始为零
     * @param limit 最大返回数量
     * @return 按 sequence 升序排列的安全 Item
     */
    List<AgentItem> listItemsAfter(UUID threadId, long afterExclusive, int limit);

    /**
     * 返回 Thread 最近的有界 Item，并恢复为 sequence 升序。
     *
     * @param threadId Thread 标识
     * @param limit 最大返回数量
     * @return 最近 Item
     */
    List<AgentItem> listRecentItems(UUID threadId, int limit);

    /**
     * 返回指定 Thread 当前已经提交的客户端安全事件 head。
     *
     * @param threadId Thread 标识
     * @return 无事件时为零
     */
    long latestItemSequence(UUID threadId);

}
