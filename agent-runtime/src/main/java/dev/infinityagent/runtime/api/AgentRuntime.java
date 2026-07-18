package dev.infinityagent.runtime.api;

import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.config.AgentHarnessConfig;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.recovery.TaskRecoveryCoordinator;
import dev.infinityagent.runtime.scheduler.AgentTaskScheduler;
import dev.infinityagent.runtime.scheduler.TaskHandle;
import dev.infinityagent.runtime.step.TurnContextSnapshot;
import dev.infinityagent.runtime.step.WorldStateProvider;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.submission.SessionSubmissionLoop;
import dev.infinityagent.runtime.submission.SubmissionReceipt;
import dev.infinityagent.runtime.support.Hashing;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.domain.workspace.WorkspaceRef;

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
 * 提供创建轮次、提交任务、Steer、中断和恢复的 Runtime 门面。
 */
public final class AgentRuntime implements AutoCloseable {
    private final AgentStateStore stateStore;
    private final AgentTaskScheduler scheduler;
    private final TaskRecoveryCoordinator recoveryCoordinator;
    private final WorldStateProvider worldStateProvider;
    private final AgentHarnessConfig config;
    private final Clock clock;
    private final Map<UUID, SessionSubmissionLoop> submissionLoops = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * 创建 Runtime 门面，并组装任务恢复协调器。
     *
     * @param stateStore 持久化状态端口
     * @param scheduler 有界任务调度器
     * @param worldStateProvider 世界状态提供器
     * @param config Runtime 限制和预算
     * @param clock 统一时钟
     */
    public AgentRuntime(
            AgentStateStore stateStore,
            AgentTaskScheduler scheduler,
            WorldStateProvider worldStateProvider,
            AgentHarnessConfig config,
            Clock clock
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
        this.worldStateProvider = Objects.requireNonNull(
                worldStateProvider,
                "worldStateProvider must not be null"
        );
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.recoveryCoordinator = new TaskRecoveryCoordinator(stateStore, scheduler, clock);
    }

    /**
     * 向指定 Thread 提交用户输入；活动任务存在时可能转化为 Steer。
     *
     * @param command 包含稳定 Turn、Task 和用户消息标识的提交命令
     * @return 启动或 Steer 后的提交回执
     */
    public SubmissionReceipt submitTurn(RunTurnCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        ensureOpen();
        requireThread(command.threadId());
        return submissionLoop(command.threadId()).submit(command);
    }

    /**
     * 同步提交并等待一个 Agent Turn 到达持久化终态。
     *
     * <p>当提交被 Steer 到其他节点持有的任务时，本节点没有本地 Future 可等待，
     * 因而要求调用方改用异步提交并消费持久化事件。</p>
     *
     * @param command 轮次提交命令
     * @return 任务终态结果
     */
    public RunTurnResult runTurn(RunTurnCommand command) {
        SubmissionReceipt receipt = submitTurn(command);
        if (!receipt.taskHandle().isLocal()) {
            throw new IllegalStateException(
                    "Turn was steered to a task owned by another Infinity Agent runtime instance; "
                            + "use submitTurn and consume durable events instead: " + receipt.taskId()
            );
        }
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
     * 将补充用户消息直接写入指定 Turn 的输入队列。
     *
     * <p>该低层入口不会创建新 Task；消息只会在 Agent Loop 的安全点被吸收，
     * 避免在模型采样或工具派发中途改变当前 Step 语义。</p>
     *
     * @param threadId 会话标识
     * @param turnId 目标轮次标识
     * @param message 补充用户消息
     */
    public void steer(UUID threadId, UUID turnId, String message) {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(message, "message must not be null");
        stateStore.enqueueInput(
                UUID.randomUUID(),
                threadId,
                turnId,
                message,
                false,
                clock.instant()
        );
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
     * <p>该方法只由 Thread 专属 Submission Loop 调用，因此同一 Thread 内不会并发
     * 创建两个新任务；跨 JVM 唯一执行权仍由后续任务 Lease 保证。</p>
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
        stateStore.createTurn(command.turnId(), thread.id(), command.userMessage(), now);
        stateStore.updateTurnStatus(command.turnId(), TurnStatus.QUEUED, now);

        String configurationFingerprint = configurationFingerprint(
                thread.modelRef(),
                thread.workspaceRef()
        );
        TurnContextSnapshot provisional = new TurnContextSnapshot(
                thread.id(),
                command.turnId(),
                command.taskId(),
                thread.modelRef(),
                thread.workspaceRef(),
                config.maxSteps(),
                config.maxOutputTokens(),
                config.parallelToolCalls(),
                configurationFingerprint,
                "pending",
                command.userMessage()
        );
        String initialWorkspaceRevision = worldStateProvider
                .capture(provisional)
                .workspaceRevision();
        AgentTask task = AgentTask.regular(
                command.taskId(),
                thread.id(),
                command.turnId(),
                thread.modelRef(),
                config.maxSteps(),
                config.maxOutputTokens(),
                config.parallelToolCalls(),
                configurationFingerprint,
                initialWorkspaceRevision,
                now
        ).withStatus(TaskStatus.QUEUED, now);
        stateStore.insertTask(task);
        stateStore.appendTranscript(
                UUID.randomUUID(),
                thread.id(),
                command.turnId(),
                task.id(),
                null,
                TranscriptEntryType.USER,
                null,
                null,
                null,
                command.userMessage(),
                now
        );
        stateStore.appendItem(
                UUID.randomUUID(),
                thread.id(),
                command.turnId(),
                task.id(),
                null,
                AgentItemType.USER_MESSAGE,
                EventPayloads.text("messageId", command.turnId().toString()),
                now
        );
        stateStore.appendItem(
                UUID.randomUUID(),
                thread.id(),
                command.turnId(),
                task.id(),
                null,
                AgentItemType.TASK_QUEUED,
                EventPayloads.task(task.id(), TaskStatus.QUEUED.name(), task.attempt()),
                now
        );
        return task;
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
                .orElseThrow(() -> new IllegalArgumentException("Unknown thread: " + threadId));
    }

    /**
     * 为影响 Agent Loop 语义的模型和预算配置生成稳定指纹。
     *
     * <p>恢复任务时可以用该指纹识别配置漂移，防止在不同预算或模型下无提示续跑。</p>
     *
     * @param modelRef 模型引用
     * @param workspaceRef 工作区引用
     * @return SHA-256 配置指纹
     */
    private String configurationFingerprint(ModelRef modelRef, WorkspaceRef workspaceRef) {
        return Hashing.sha256(String.join(
                "\n",
                modelRef.providerId(),
                modelRef.modelId(),
                workspaceRef.workspaceId(),
                workspaceRef.workingDirectory(),
                Integer.toString(config.maxSteps()),
                Integer.toString(config.maxOutputTokens()),
                Boolean.toString(config.parallelToolCalls())
        ));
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
