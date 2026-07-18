package dev.infinityagent.controlplane.application;

import dev.infinityagent.controlplane.api.error.TaskNotFoundException;
import dev.infinityagent.controlplane.api.error.ThreadNotFoundException;
import dev.infinityagent.controlplane.workspace.WorkspaceBindingService;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.api.RunTurnCommand;
import dev.infinityagent.runtime.api.RunTurnResult;
import dev.infinityagent.runtime.submission.SubmissionReceipt;
import dev.infinityagent.runtime.scheduler.TaskHandle;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 为 HTTP 控制器提供稳定的应用服务边界。
 */
@Service
public class AgentFacade {
    private final AgentStateStore stateStore;
    private final AgentRuntime agentRuntime;
    private final WorkspaceBindingService workspaceBindingService;
    private final Clock clock;
    /**
     * 创建控制面应用服务，并注入状态存储、Runtime 和统一时钟。
     */
    public AgentFacade(
            AgentStateStore stateStore,
            AgentRuntime agentRuntime,
            WorkspaceBindingService workspaceBindingService,
            Clock clock
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.agentRuntime = Objects.requireNonNull(agentRuntime, "agentRuntime must not be null");
        this.workspaceBindingService = Objects.requireNonNull(
                workspaceBindingService,
                "workspaceBindingService must not be null"
        );
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }
    /**
     * 创建新的持久化 Agent Thread。
     */
    public AgentThread createThread(String providerId, String modelId) {
        return createThread(providerId, modelId, null, null);
    }

    /**
     * 创建并持久化绑定指定代码工作区的 Agent Thread。
     *
     * @param providerId 模型供应商标识
     * @param modelId 模型标识
     * @param workspaceId 可选工作区标识
     * @param workingDirectory 可选相对工作目录
     * @return 新建 Agent Thread
     */
    public AgentThread createThread(
            String providerId,
            String modelId,
            String workspaceId,
            String workingDirectory
    ) {
        UUID threadId = UUID.randomUUID();
        WorkspaceRef workspaceRef = workspaceBindingService.bind(workspaceId, workingDirectory);
        return stateStore.createThread(
                threadId,
                new ModelRef(providerId, modelId),
                workspaceRef,
                clock.instant()
        );
    }
    /**
     * 查询 Agent Thread，不存在时抛出业务异常。
     */
    public AgentThread getThread(UUID threadId) {
        return stateStore.findThread(threadId)
                .orElseThrow(() -> new ThreadNotFoundException(threadId));
    }
    /**
     * 查询 Agent Task，不存在时抛出业务异常。
     */
    public AgentTask getTask(UUID taskId) {
        return stateStore.findTask(taskId)
                .orElseThrow(() -> new TaskNotFoundException(taskId));
    }
    /**
     * 查询指定 Thread 的追加式生命周期事件。
     */
    public List<AgentItem> listItems(UUID threadId) {
        getThread(threadId);
        return stateStore.listItems(threadId);
    }
    /**
     * 向指定 Thread 提交用户输入；活动任务存在时可能转化为 Steer。
     */
    public SubmissionReceipt submitTurn(UUID threadId, String message) {
        getThread(threadId);
        return agentRuntime.submitTurn(new RunTurnCommand(threadId, message));
    }
    /**
     * 同步提交并等待一个 Agent Turn 到达持久化终态。
     */
    public RunTurnResult runTurn(UUID threadId, String message) {
        getThread(threadId);
        return agentRuntime.runTurn(new RunTurnCommand(threadId, message));
    }
    /**
     * 请求中断指定 Agent 任务。
     */
    public boolean interruptTask(UUID taskId) {
        getTask(taskId);
        return agentRuntime.interruptTask(taskId);
    }
    /**
     * 扫描租约失效的任务，并执行恢复或人工对账决策。
     */
    public List<UUID> recoverAbandonedTasks() {
        return agentRuntime.recoverAbandonedTasks().stream()
                .map(TaskHandle::taskId)
                .toList();
    }
}
