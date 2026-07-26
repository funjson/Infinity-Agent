package dev.infinityagent.collaboration;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Pattern;

/**
 * 提供与 Codex 多代理 v2 同语义的根树控制面。
 *
 * <p>该类只实现父子 Agent、Mailbox、并发许可和生命周期协作，不使用通用 DAG、
 * Actor 或工作流框架扩展语义。子代理仍然运行完整 Agent Runtime，而不是普通函数。</p>
 */
public final class AgentControl {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(AgentControl.class);
    private static final Pattern TASK_NAME = Pattern.compile("[a-z0-9][a-z0-9_]{0,63}");
    private static final Set<SubagentStatus> RUNNABLE = Set.of(
            SubagentStatus.CREATED,
            SubagentStatus.IDLE,
            SubagentStatus.COMPLETED,
            SubagentStatus.FAILED,
            SubagentStatus.INTERRUPTED
    );
    private final CollaborationStore store;
    private final SubagentRuntime runtime;
    private final SubagentWorkspace workspace;
    private final Clock clock;
    private final int maximumAgents;
    private final int maximumDepth;
    private final int maximumConcurrent;

    /**
     * 创建根树控制面并固定总量、嵌套深度和执行并发限制。
     */
    public AgentControl(
            CollaborationStore store,
            SubagentRuntime runtime,
            SubagentWorkspace workspace,
            Clock clock,
            int maximumAgents,
            int maximumDepth,
            int maximumConcurrent
    ) {
        this.store = Objects.requireNonNull(store, "store 不能为空");
        this.runtime = Objects.requireNonNull(runtime, "runtime 不能为空");
        this.workspace = Objects.requireNonNull(workspace, "workspace 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
        if (maximumAgents < 1 || maximumDepth < 1 || maximumConcurrent < 1) {
            throw new IllegalArgumentException("子代理限制必须为正数");
        }
        this.maximumAgents = maximumAgents;
        this.maximumDepth = maximumDepth;
        this.maximumConcurrent = maximumConcurrent;
    }

    /**
     * 预留规范路径和独立工作区，并启动一个完整子代理。
     *
     * @param parentThreadId 父 Agent Thread
     * @param taskName 稳定任务名称
     * @param task 子任务说明
     * @param fork 历史继承范围
     * @return 已创建子代理
     */
    public SubagentNode spawn(
            UUID parentThreadId,
            String taskName,
            String task,
            HistoryFork fork
    ) {
        return spawn(parentThreadId, taskName, task, fork, CancellationSignal.NONE);
    }

    /**
     * 预留规范路径和独立工作区，并在根树执行许可可用时启动完整子代理。
     *
     * <p>Codex 的共享 Agent 执行限制器会等待容量，而不是因为瞬时并发达到上限就丢弃
     * 已创建 Agent。Infinity 在工具线程中采用可取消的同步等待，避免再增加一层 Future
     * 和调度器，同时保持相同的背压语义。</p>
     *
     * @param parentThreadId 父 Agent Thread
     * @param taskName 稳定任务名称
     * @param task 子任务说明
     * @param fork 历史继承范围
     * @param cancellationSignal 当前工具调用取消信号
     * @return 已创建并进入运行状态的子代理
     */
    public SubagentNode spawn(
            UUID parentThreadId,
            String taskName,
            String task,
            HistoryFork fork,
            CancellationSignal cancellationSignal
    ) {
        String normalizedName = validateTaskName(taskName);
        String normalizedTask = requireText(task, "task");
        Objects.requireNonNull(fork, "fork 不能为空");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        SubagentRuntime.ParentContext parent = runtime.parentContext(parentThreadId);
        SubagentNode parentNode = store.find(parentThreadId).orElse(null);
        UUID rootThreadId = parentNode == null ? parentThreadId : parentNode.rootThreadId();
        String parentPath = parentNode == null ? "/root" : parentNode.canonicalPath();
        int depth = parentNode == null ? 1 : parentNode.depth() + 1;
        UUID childThreadId = UUID.randomUUID();
        var childWorkspace = workspace.provision(parent.workspaceRef(), childThreadId);
        Instant now = clock.instant();
        SubagentNode node = new SubagentNode(
                childThreadId,
                rootThreadId,
                parentThreadId,
                parentPath + "/" + normalizedName,
                normalizedName,
                depth,
                childWorkspace,
                SubagentStatus.CREATED,
                now,
                now
        );
        if (!store.reserve(node, maximumAgents, maximumDepth)) {
            workspace.releaseFailedProvision(childWorkspace);
            throw new IllegalStateException("子代理总量、深度或任务路径已达到限制");
        }
        try {
            // 根树容量是背压边界。等待期间节点保持 CREATED，尚未启动模型或产生工具副作用。
            while (!store.tryAcquireExecution(
                    rootThreadId,
                    childThreadId,
                    maximumConcurrent
            )) {
                cancellationSignal.throwIfCancellationRequested();
                LockSupport.parkNanos(Duration.ofMillis(25).toNanos());
            }
            if (!store.transition(
                    childThreadId,
                    Set.of(SubagentStatus.CREATED),
                    SubagentStatus.RUNNING,
                    clock.instant()
            )) {
                throw new IllegalStateException("子代理状态已经变化，不能开始执行");
            }
            runtime.start(node, normalizedTask, fork).whenComplete((completion, failure) -> {
                if (failure != null) {
                    complete(childThreadId, SubagentStatus.FAILED, "子代理执行失败");
                    return;
                }
                complete(childThreadId, completion.status(), completion.summary());
            });
            LOGGER.info(
                    "infinity.agent.subagent.spawned",
                    AgentLogContext.thread(parentThreadId),
                    "childThreadId=" + childThreadId + " depth=" + depth
            );
            return store.find(childThreadId).orElseThrow();
        } catch (RuntimeException failure) {
            store.releaseExecution(rootThreadId, childThreadId);
            store.transition(
                    childThreadId,
                    Set.of(SubagentStatus.CREATED, SubagentStatus.RUNNING),
                    SubagentStatus.FAILED,
                    clock.instant()
            );
            throw failure;
        }
    }

    /**
     * 追加普通 Mailbox 消息；该操作不会主动启动空闲 Agent。
     */
    public MailboxEntry sendMessage(
            UUID senderThreadId,
            String target,
            UUID messageId,
            String content
    ) {
        return deliver(senderThreadId, target, messageId, content, MailboxEntry.Kind.MESSAGE, false);
    }

    /**
     * 追加后续任务；目标空闲时启动新 Turn，活动时在安全点注入。
     */
    public MailboxEntry followupTask(
            UUID senderThreadId,
            String target,
            UUID messageId,
            String content
    ) {
        return deliver(senderThreadId, target, messageId, content, MailboxEntry.Kind.FOLLOWUP, true);
    }

    /**
     * 中断目标当前 Turn，但保留子代理身份供后续消息使用。
     */
    public boolean interrupt(UUID senderThreadId, String target) {
        SubagentNode node = resolveTarget(senderThreadId, target);
        boolean interrupted = runtime.interrupt(node);
        if (interrupted) {
            store.transition(
                    node.threadId(),
                    Set.of(SubagentStatus.RUNNING),
                    SubagentStatus.INTERRUPTED,
                    clock.instant()
            );
            store.releaseExecution(node.rootThreadId(), node.threadId());
        }
        return interrupted;
    }

    /**
     * 查询当前根树中的子代理。
     */
    public List<SubagentNode> list(UUID requesterThreadId, String pathPrefix) {
        return store.list(rootOf(requesterThreadId), pathPrefix);
    }

    /**
     * 等待 Mailbox 更新、目标终态、取消或超时，不返回消息正文。
     *
     * @param requesterThreadId 等待方 Agent
     * @param afterSequence 已观察游标
     * @param timeout 最大等待时间
     * @param cancellationSignal 当前工具取消信号
     * @return 紧凑更新快照
     */
    public WaitResult waitForUpdates(
            UUID requesterThreadId,
            long afterSequence,
            Duration timeout,
            CancellationSignal cancellationSignal
    ) {
        if (afterSequence < 0 || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("Mailbox 游标或等待时间不合法");
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            cancellationSignal.throwIfCancellationRequested();
            List<MailboxEntry> updates = store.listAfter(requesterThreadId, afterSequence);
            if (!updates.isEmpty()) {
                long cursor = updates.get(updates.size() - 1).sequence();
                return new WaitResult(cursor, updates.size(), summarizeKinds(updates), false);
            }
            if (System.nanoTime() >= deadline) {
                return new WaitResult(afterSequence, 0, List.of(), true);
            }
            // wait_agent 是工具线程内的有界等待，不创建额外 Future 或常驻调度任务。
            LockSupport.parkNanos(Duration.ofMillis(25).toNanos());
        }
    }

    /**
     * 接收子代理终态，并向父 Agent Mailbox 写入不主动触发 Turn 的完成通知。
     */
    public void complete(UUID childThreadId, SubagentStatus terminal, String summary) {
        if (!Set.of(
                SubagentStatus.COMPLETED,
                SubagentStatus.FAILED,
                SubagentStatus.INTERRUPTED
        ).contains(terminal)) {
            throw new IllegalArgumentException("子代理完成回调必须使用终止状态");
        }
        SubagentNode child = store.find(childThreadId)
                .orElseThrow(() -> new IllegalArgumentException("未知子代理"));
        boolean completed = store.transition(
                childThreadId,
                Set.of(SubagentStatus.RUNNING),
                terminal,
                clock.instant()
        );
        if (!completed) {
            // 中断或其他终态已经赢得 CAS 时，晚到完成回调不得重复发送完成消息。
            return;
        }
        store.releaseExecution(child.rootThreadId(), childThreadId);
        store.append(new MailboxEntry(
                0,
                UUID.randomUUID(),
                child.rootThreadId(),
                childThreadId,
                child.parentThreadId(),
                MailboxEntry.Kind.COMPLETION,
                requireText(summary, "summary"),
                clock.instant()
        ));
    }

    /**
     * 持久化消息并按 send_message 或 followup_task 语义投递 Runtime。
     */
    private MailboxEntry deliver(
            UUID senderThreadId,
            String target,
            UUID messageId,
            String content,
            MailboxEntry.Kind kind,
            boolean triggerTurn
    ) {
        SubagentNode node = resolveTarget(senderThreadId, target);
        MailboxEntry entry = store.append(new MailboxEntry(
                0,
                Objects.requireNonNull(messageId, "messageId 不能为空"),
                node.rootThreadId(),
                senderThreadId,
                node.threadId(),
                kind,
                requireText(content, "content"),
                clock.instant()
        ));
        runtime.deliver(node, entry.content(), triggerTurn);
        return entry;
    }

    /**
     * 在请求方根树内解析目标，禁止跨根 Agent 树投递。
     */
    private SubagentNode resolveTarget(UUID requesterThreadId, String target) {
        return store.resolve(rootOf(requesterThreadId), requireText(target, "target"))
                .orElseThrow(() -> new IllegalArgumentException("根 Agent 树中不存在目标子代理"));
    }

    /**
     * 返回请求方所属根 Agent Thread。
     */
    private UUID rootOf(UUID requesterThreadId) {
        return store.find(requesterThreadId)
                .map(SubagentNode::rootThreadId)
                .orElse(requesterThreadId);
    }

    /**
     * 校验任务名称符合 Codex v2 的小写字母、数字和下划线约束。
     */
    private static String validateTaskName(String taskName) {
        String normalized = requireText(taskName, "taskName");
        if (!TASK_NAME.matcher(normalized).matches()) {
            throw new IllegalArgumentException("任务名称只能包含小写字母、数字和下划线");
        }
        return normalized;
    }

    /**
     * 汇总 Mailbox 更新类型而不泄漏正文。
     */
    private static List<String> summarizeKinds(List<MailboxEntry> updates) {
        return updates.stream().map(entry -> entry.kind().name()).distinct().toList();
    }

    /**
     * 校验文本字段非空并返回去除首尾空白后的值。
     */
    private static String requireText(String value, String field) {
        String normalized = Objects.requireNonNull(value, field + " 不能为空").strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }

    /**
     * 表示 wait_agent 的紧凑结果，不携带 Mailbox 正文。
     *
     * @param cursor 最新 Mailbox 游标
     * @param updateCount 更新数量
     * @param updateKinds 更新类型
     * @param timedOut 是否超时
     */
    public record WaitResult(
            long cursor,
            int updateCount,
            List<String> updateKinds,
            boolean timedOut
    ) {
        /**
         * 校验等待结果的游标、计数和更新类型。
         */
        public WaitResult {
            if (cursor < 0 || updateCount < 0) {
                throw new IllegalArgumentException("等待结果游标和计数不能为负数");
            }
            updateKinds = List.copyOf(Objects.requireNonNull(updateKinds, "updateKinds 不能为空"));
        }
    }
}
