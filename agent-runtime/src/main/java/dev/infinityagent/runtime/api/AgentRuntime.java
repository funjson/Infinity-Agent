package dev.infinityagent.runtime.api;

import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.config.AgentHarnessConfig;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.exception.AgentThreadNotFoundException;
import dev.infinityagent.runtime.recovery.TaskRecoveryCoordinator;
import dev.infinityagent.runtime.model.TurnModelSnapshotResolver;
import dev.infinityagent.runtime.scheduler.AgentTaskScheduler;
import dev.infinityagent.runtime.scheduler.TaskHandle;
import dev.infinityagent.runtime.step.TurnConfigurationFingerprint;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.store.ActiveTaskCreation;
import dev.infinityagent.runtime.store.ItemWrite;
import dev.infinityagent.runtime.submission.SessionSubmissionLoop;
import dev.infinityagent.runtime.submission.SubmissionReceipt;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.model.info.ModelInfoCatalog;
import dev.infinityagent.domain.model.TaskModelSnapshot;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 提供创建轮次、提交任务、中断和恢复的 Runtime 门面。
 */
public final class AgentRuntime implements AutoCloseable {
    private final AgentStateStore stateStore;
    private final AgentTaskScheduler scheduler;
    private final TaskRecoveryCoordinator recoveryCoordinator;
    private final ModelInfoCatalog modelInfoCatalog;
    private final TurnModelSnapshotResolver modelSnapshotResolver;
    private final AgentHarnessConfig config;
    private final Clock clock;
    private final Map<UUID, SessionSubmissionLoop> submissionLoops = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * 创建 Runtime 门面，并组装任务恢复协调器。
     *
     * @param stateStore 持久化状态端口
     * @param scheduler 有界任务调度器
     * @param modelInfoCatalog 当前节点可用的模型目录
     * @param config Runtime 限制和预算
     * @param clock 统一时钟
     */
    public AgentRuntime(
            AgentStateStore stateStore,
            AgentTaskScheduler scheduler,
            ModelInfoCatalog modelInfoCatalog,
            AgentHarnessConfig config,
            Clock clock
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
        this.modelInfoCatalog = Objects.requireNonNull(
                modelInfoCatalog,
                "modelInfoCatalog must not be null"
        );
        this.modelSnapshotResolver = new TurnModelSnapshotResolver(this.modelInfoCatalog);
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.recoveryCoordinator = new TaskRecoveryCoordinator(
                stateStore,
                scheduler,
                modelSnapshotResolver,
                clock
        );
    }

    /**
     * 向指定 Thread 提交用户输入并启动新的 Turn。
     *
     * @param command 包含稳定 Turn、Task 和用户消息标识的提交命令
     * @return 新 Turn 的提交回执
     */
    public SubmissionReceipt submitTurn(RunTurnCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        ensureOpen();
        requireThread(command.threadId());
        return submissionLoop(command.threadId()).submit(command);
    }

    /**
     * 向指定活动 Turn 显式追加 Steer 输入。
     *
     * <p>该入口要求调用方提供 {@code expectedTurnId}，与 Codex 公开的 turn/steer
     * fencing 语义一致。目标 Turn 已结束或发生变化时请求直接失败，不会漂移到后续 Turn。</p>
     *
     * @param command 带 expected Turn 的 Steer 命令
     * @return 已写入持久化 Inbox 的 Steer 回执
     */
    public SubmissionReceipt steerTurn(SteerTurnCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        ensureOpen();
        requireThread(command.threadId());
        return submissionLoop(command.threadId()).steer(command);
    }

    /**
     * 同步提交并等待一个 Agent Turn 到达持久化终态，仅供模块测试和嵌入式诊断使用。
     *
     * <p>生产控制面不暴露该阻塞入口；对外协议只接受异步
     * {@link #submitTurn(RunTurnCommand)} 并返回持久化回执。</p>
     *
     * @param command 轮次提交命令
     * @return 任务终态结果
     */
    public RunTurnResult runTurn(RunTurnCommand command) {
        SubmissionReceipt receipt = submitTurn(command);
        try {
            return receipt.taskHandle().completion().get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            interruptThread(command.threadId());
            throw new IllegalStateException("Interrupted while waiting for turn", interrupted);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("Turn execution failed", cause);
        }
    }

    /**
     * 请求中断指定 Agent 任务。
     *
     * @param taskId 任务标识
     * @return 成功写入或观察到中断时返回 {@code true}
     */
    public boolean interruptTask(UUID taskId) {
        ensureOpen();
        return scheduler.interrupt(taskId, TaskAbortReason.USER_INTERRUPTED);
    }

    /**
     * 重新调度已经由外部持久化事件推进回 {@link TaskStatus#QUEUED} 的任务。
     *
     * <p>该入口用于审批决定等“不阻塞等待”的恢复路径。审批存储先在事务中写入决定并
     * 把同一 Task Attempt 恢复为 QUEUED，控制面随后调用本方法申请本地执行槽位。
     * Runtime 不在这里修改业务状态，避免数据库决定与 JVM 调度之间形成双重事实源。</p>
     *
     * @param taskId 已恢复为可调度状态的任务标识
     * @return 本地或分离的任务句柄
     */
    public TaskHandle resumeTask(UUID taskId) {
        Objects.requireNonNull(taskId, "taskId must not be null");
        ensureOpen();
        AgentTask task = stateStore.findTask(taskId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown task: " + taskId));
        if (task.status() != TaskStatus.QUEUED && task.status() != TaskStatus.RECOVERING) {
            throw new IllegalStateException(
                    "Task is not resumable from status " + task.status() + ": " + taskId
            );
        }
        return scheduler.submit(taskId);
    }
    /**
     * 请求中断指定 Thread 当前的活动任务。
     *
     * <p>中断操作通过同一 Submission Loop 排队，确保它与并发提交之间具有确定顺序。</p>
     *
     * @param threadId 会话标识
     * @return 找到并请求中断活动任务时返回 {@code true}
     */
    public boolean interruptThread(UUID threadId) {
        ensureOpen();
        requireThread(threadId);
        return submissionLoop(threadId).interrupt(TaskAbortReason.USER_INTERRUPTED);
    }

    /**
     * 扫描租约失效的任务，并执行恢复或人工对账决策。
     *
     * @return 本节点成功认领并重新调度的任务句柄
     */
    public java.util.List<TaskHandle> recoverAbandonedTasks() {
        ensureOpen();
        return recoveryCoordinator.recoverAbandonedTasks();
    }

    /**
     * 在没有活动任务时原子化准备新的 Turn、Task、Transcript 和生命周期事件。
     *
     * <p>该方法只由 Thread 专属 Submission Loop 调用，因此当前 JVM 内不会并发创建
     * 两个新任务。跨 JVM 的同时 START 由 Store 的 Active Turn 槽位事务裁决；失败节点
     * 收到显式冲突后可以重读并条件投递一次 Steer。Lease 只保护后续执行权，不能替代
     * Turn/Task 创建唯一性。</p>
     *
     * @param command 新轮次提交命令
     * @return 已进入 QUEUED 状态的持久化任务
     */
    AgentTask createTask(RunTurnCommand command) {
        AgentThread thread = requireThread(command.threadId());
        if (thread.status().isTerminal()) {
            throw new IllegalStateException("Thread is terminal: " + thread.status());
        }
        if (thread.status() == ThreadStatus.RUNNING
                || thread.status() == ThreadStatus.RECOVERING
                || thread.status() == ThreadStatus.WAITING_APPROVAL) {
            throw new IllegalStateException(
                    "Thread has durable active work but no local scheduler owner: " + thread.id()
            );
        }

        Instant now = clock.instant();
        // 模型执行契约在 Turn 创建时冻结为无凭证快照并随 Task 持久化；后续 Step
        // 只允许当前节点证明兼容，不能用热更新后的目录覆盖历史协议或能力。
        TaskModelSnapshot modelSnapshot = modelSnapshotResolver.capture(thread.modelRef());
        String configurationFingerprint = TurnConfigurationFingerprint.calculate(
                modelSnapshot,
                thread.workspaceRef(),
                config.maxSteps(),
                config.maxOutputTokens(),
                config.parallelToolCalls()
        );
        // Task 创建只冻结 Turn 级执行配置。动态世界状态必须等到实际 Step 开始后捕获，
        // 否则这里的预捕获既不会被模型使用，又会让 Task 创建与首个 Step 观察到不同修订。
        AgentTask task = AgentTask.create(
                command.taskId(),
                thread.id(),
                command.turnId(),
                command.taskKind(),
                modelSnapshot,
                config.maxSteps(),
                config.maxOutputTokens(),
                config.parallelToolCalls(),
                configurationFingerprint,
                now
        ).withStatus(TaskStatus.QUEUED, now);
        // Active Turn 槽位、Turn、Task 和排队事件必须一起提交。首条 USER 历史延迟到
        // 第一个模型步骤：Codex 会先记录初始世界状态，再记录新用户输入，随后才采样。
        // 当前 JVM 的 Submission Loop 只负责有序分发，跨 JVM 唯一性由存储层锁定
        // Thread 并写入 active_task_id 来裁决。
        return stateStore.createActiveTask(new ActiveTaskCreation(
                task,
                command.inputKind(),
                command.userMessage(),
                new ItemWrite(
                        UUID.randomUUID(),
                        command.inputKind() == dev.infinityagent.domain.turn.TurnInputKind.USER
                                ? AgentItemType.USER_MESSAGE
                                : AgentItemType.INTERNAL_CONTEXT_ADDED,
                        EventPayloads.text("messageId", command.turnId().toString()), now
                ),
                new ItemWrite(
                        UUID.randomUUID(), AgentItemType.TASK_QUEUED,
                        EventPayloads.task(task.id(), TaskStatus.QUEUED.name(), task.attempt()), now
                ),
                now
        ));
    }

    /**
     * 获取或惰性创建指定 Thread 的单线程提交循环。
     *
     * @param threadId 会话标识
     * @return Thread 专属提交循环
     */
    private SessionSubmissionLoop submissionLoop(UUID threadId) {
        return submissionLoops.computeIfAbsent(threadId, id -> new SessionSubmissionLoop(
                id,
                stateStore,
                scheduler,
                this::createTask,
                clock,
                config.submissionQueueCapacity()
        ));
    }

    /**
     * 读取会话，不存在时拒绝请求。
     *
     * @param threadId 会话标识
     * @return 持久化会话
     */
    private AgentThread requireThread(UUID threadId) {
        return stateStore.findThread(threadId)
                .orElseThrow(() -> new AgentThreadNotFoundException(threadId));
    }

    /**
     * 拒绝在 Runtime 关闭后继续接受新操作。
     */
    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("AgentRuntime is closed");
        }
    }
    /**
     * 关闭所有 Thread 提交循环和任务调度器。
     *
     * <p>关闭操作具有幂等性；第一次调用负责发出中断并释放本地执行资源。</p>
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        for (SessionSubmissionLoop loop : new ArrayList<>(submissionLoops.values())) {
            loop.close();
        }
        submissionLoops.clear();
        scheduler.close();
    }
}
