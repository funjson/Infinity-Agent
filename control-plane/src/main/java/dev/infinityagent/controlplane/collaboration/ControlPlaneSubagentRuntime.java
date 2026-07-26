package dev.infinityagent.controlplane.collaboration;

import dev.infinityagent.collaboration.HistoryFork;
import dev.infinityagent.collaboration.SubagentNode;
import dev.infinityagent.collaboration.SubagentRuntime;
import dev.infinityagent.collaboration.SubagentStatus;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.governance.ProductionGovernance;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.api.RunTurnCommand;
import dev.infinityagent.runtime.api.SteerTurnCommand;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.submission.SubmissionReceipt;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * 把子代理控制语义映射到现有 Thread、Turn、Steer 和调度器。
 */
public final class ControlPlaneSubagentRuntime implements SubagentRuntime {
    private static final int MAXIMUM_FORK_CHARACTERS = 120_000;
    private static final int MAXIMUM_COMPLETION_CHARACTERS = 32_000;
    private static final Set<TranscriptEntryType> FORKED_TYPES = Set.of(
            TranscriptEntryType.USER,
            TranscriptEntryType.ASSISTANT_TEXT,
            TranscriptEntryType.ASSISTANT_TOOL_CALL,
            TranscriptEntryType.TOOL_RESULT
    );
    private final AgentStateStore stateStore;
    private final Supplier<AgentRuntime> runtimeSupplier;
    private final ProductionGovernance governance;
    private final Clock clock;

    /**
     * 创建子代理 Runtime 适配器。
     */
    public ControlPlaneSubagentRuntime(
            AgentStateStore stateStore,
            Supplier<AgentRuntime> runtimeSupplier,
            ProductionGovernance governance,
            Clock clock
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
        this.runtimeSupplier = Objects.requireNonNull(runtimeSupplier, "runtimeSupplier 不能为空");
        this.governance = Objects.requireNonNull(governance, "governance 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
    }

    /**
     * 从持久化父 Thread 返回租户、模型和工作区创建上下文。
     */
    @Override
    public ParentContext parentContext(UUID threadId) {
        AgentThread parent = stateStore.findThread(threadId)
                .orElseThrow(() -> new IllegalArgumentException("父 Agent Thread 不存在"));
        return new ParentContext(
                parent.tenantRef(),
                parent.modelRef(),
                parent.workspaceRef()
        );
    }

    /**
     * 创建子 Thread，并以内部上下文来源提交首个子任务 Turn。
     */
    @Override
    public CompletionStage<Completion> start(
            SubagentNode node,
            String initialTask,
            HistoryFork fork
    ) {
        AgentThread parent = stateStore.findThread(node.parentThreadId())
                .orElseThrow(() -> new IllegalArgumentException("父 Agent Thread 不存在"));
        stateStore.createThread(
                node.threadId(),
                parent.tenantRef(),
                parent.modelRef(),
                node.workspaceRef(),
                clock.instant()
        );
        String context = buildInitialContext(parent.id(), initialTask, fork);
        RunTurnCommand command = RunTurnCommand.internalContext(node.threadId(), context);
        governance.admitTask(parent.tenantRef(), command.taskId());
        SubmissionReceipt receipt;
        try {
            receipt = runtime().submitTurn(command);
        } catch (RuntimeException failure) {
            governance.releaseTask(parent.tenantRef(), command.taskId());
            throw failure;
        }
        return receipt.taskHandle().completion().handle((result, failure) -> {
            governance.releaseTask(parent.tenantRef(), command.taskId());
            if (failure != null) {
                return new Completion(SubagentStatus.FAILED, "子代理执行失败");
            }
            SubagentStatus status = result.interrupted()
                    ? SubagentStatus.INTERRUPTED
                    : result.taskStatus() == dev.infinityagent.domain.task.TaskStatus.COMPLETED
                            ? SubagentStatus.COMPLETED
                            : SubagentStatus.FAILED;
            String summary = result.finalText().isBlank()
                    ? result.errorCode()
                    : result.finalText();
            return new Completion(status, truncate(summary, MAXIMUM_COMPLETION_CHARACTERS));
        });
    }

    /**
     * followup_task 在活动 Turn 使用内部 Steer，在空闲 Agent 上创建新 Turn。
     *
     * <p>send_message 不主动创建 Turn；它的持久化 Mailbox 会由世界状态提供器在目标
     * Agent 下一次采样时注入。</p>
     */
    @Override
    public void deliver(SubagentNode node, String content, boolean triggerTurn) {
        if (!triggerTurn) {
            return;
        }
        AgentTask active = stateStore.findActiveTaskForThread(node.threadId()).orElse(null);
        String fragment = mailboxFragment(content);
        if (active != null) {
            runtime().steerTurn(SteerTurnCommand.internalContext(
                    node.threadId(),
                    active.turnId(),
                    fragment
            ));
            return;
        }
        RunTurnCommand command = RunTurnCommand.internalContext(node.threadId(), fragment);
        AgentThread thread = stateStore.findThread(node.threadId()).orElseThrow();
        governance.admitTask(thread.tenantRef(), command.taskId());
        try {
            SubmissionReceipt receipt = runtime().submitTurn(command);
            receipt.taskHandle().completion().whenComplete((result, failure) ->
                    governance.releaseTask(thread.tenantRef(), command.taskId())
            );
        } catch (RuntimeException failure) {
            governance.releaseTask(thread.tenantRef(), command.taskId());
            throw failure;
        }
    }

    /**
     * 中断目标子代理当前活动 Turn。
     */
    @Override
    public boolean interrupt(SubagentNode node) {
        return runtime().interruptThread(node.threadId());
    }

    /**
     * 依据历史范围选择父 Transcript，并以低信任上下文片段承载。
     *
     * <p>Codex Core 可以直接 fork 经过 sanitize 的结构化历史。Infinity 当前跨 MySQL
     * Provider 模型统一采用 contextual fragment，这是明确工程适配；工具调用与结果仍
     * 保持成对顺序，但不会伪造供应商私有 reasoning item。</p>
     */
    private String buildInitialContext(
            UUID parentThreadId,
            String initialTask,
            HistoryFork fork
    ) {
        List<TranscriptEntry> selected = selectHistory(
                stateStore.listThreadTranscript(parentThreadId),
                fork
        );
        StringBuilder output = new StringBuilder();
        if (!selected.isEmpty()) {
            output.append("<forked-parent-history>\n");
            for (TranscriptEntry entry : selected) {
                String rendered = entry.type().name() + ": " + entry.content() + "\n";
                if (output.length() + rendered.length() > MAXIMUM_FORK_CHARACTERS) {
                    break;
                }
                output.append(rendered);
            }
            output.append("</forked-parent-history>\n");
        }
        output.append("<subagent-task>\n")
                .append(initialTask)
                .append("\n</subagent-task>");
        return output.toString();
    }

    /**
     * 过滤不可安全继承的供应商状态和旧世界状态，并应用最近 N 轮边界。
     */
    private static List<TranscriptEntry> selectHistory(
            List<TranscriptEntry> transcript,
            HistoryFork fork
    ) {
        if (fork.mode() == HistoryFork.Mode.NONE) {
            return List.of();
        }
        List<TranscriptEntry> safe = transcript.stream()
                .filter(entry -> FORKED_TYPES.contains(entry.type()))
                .toList();
        if (fork.mode() == HistoryFork.Mode.ALL) {
            return safe;
        }
        LinkedHashSet<UUID> turnIds = new LinkedHashSet<>();
        for (int index = safe.size() - 1; index >= 0 && turnIds.size() < fork.turns(); index--) {
            turnIds.add(safe.get(index).turnId());
        }
        List<TranscriptEntry> selected = new ArrayList<>();
        safe.stream().filter(entry -> turnIds.contains(entry.turnId())).forEach(selected::add);
        return List.copyOf(selected);
    }

    /**
     * 使用明确边界包装代理间输入，避免消息正文冒充系统指令。
     */
    private static String mailboxFragment(String content) {
        return "<inter-agent-message>\n" + content + "\n</inter-agent-message>";
    }

    /**
     * 按 Unicode code point 安全截断完成摘要。
     */
    private static String truncate(String value, int maximumCharacters) {
        int count = value.codePointCount(0, value.length());
        if (count <= maximumCharacters) {
            return value;
        }
        int end = value.offsetByCodePoints(0, maximumCharacters);
        return value.substring(0, end);
    }

    /**
     * 延迟解析 Runtime，避免协作工具目录与 Runtime 组装形成 Bean 循环。
     */
    private AgentRuntime runtime() {
        return Objects.requireNonNull(runtimeSupplier.get(), "AgentRuntime 尚未就绪");
    }
}
