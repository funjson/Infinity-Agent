package dev.infinityagent.controlplane.application;

import dev.infinityagent.controlplane.api.error.TaskNotFoundException;
import dev.infinityagent.controlplane.api.error.ModelNotRegisteredException;
import dev.infinityagent.controlplane.workspace.WorkspaceBindingService;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.model.info.ModelInfoCatalog;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.exception.AgentThreadNotFoundException;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.api.RunTurnCommand;
import dev.infinityagent.runtime.api.SteerTurnCommand;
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
    private final ModelInfoCatalog modelInfoCatalog;
    private final Clock clock;
    /**
     * 创建控制面应用服务，并注入状态存储、Runtime、精确模型目录和统一时钟。
     *
     * @param stateStore 持久化状态存储
     * @param agentRuntime Agent Runtime 入口
     * @param workspaceBindingService Thread 工作区绑定服务
     * @param modelInfoCatalog 精确模型准入与能力目录
     * @param clock 统一时钟
     */
    public AgentFacade(
            AgentStateStore stateStore,
            AgentRuntime agentRuntime,
            WorkspaceBindingService workspaceBindingService,
            ModelInfoCatalog modelInfoCatalog,
            Clock clock
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.agentRuntime = Objects.requireNonNull(agentRuntime, "agentRuntime must not be null");
        this.workspaceBindingService = Objects.requireNonNull(
                workspaceBindingService,
                "workspaceBindingService must not be null"
        );
        this.modelInfoCatalog = Objects.requireNonNull(modelInfoCatalog, "modelInfoCatalog 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }
    /**
     * 创建新的持久化 Agent Thread。
     *
     * @param providerId 模型供应商标识
     * @param modelId 模型标识
     * @return 使用默认工作区的新建 Thread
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
        ModelRef modelRef = new ModelRef(providerId, modelId);
        try {
            // ModelProviderCatalog 只能用于展示可发现的供应商，不能成为授权来源。
            // 精确模型校验必须在工作区解析和 Thread 持久化前完成，避免任何失败请求留下状态。
            modelInfoCatalog.require(modelRef);
        } catch (ModelException unknownModel) {
            throw new ModelNotRegisteredException(modelRef, unknownModel);
        }
        UUID threadId = UUID.randomUUID();
        WorkspaceRef workspaceRef = workspaceBindingService.bind(workspaceId, workingDirectory);
        return stateStore.createThread(
                threadId,
                modelRef,
                workspaceRef,
                clock.instant()
        );
    }
    /**
     * 查询 Agent Thread，不存在时抛出业务异常。
     */
    public AgentThread getThread(UUID threadId) {
        return stateStore.findThread(threadId)
                .orElseThrow(() -> new AgentThreadNotFoundException(threadId));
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
     * 向指定 Thread 提交用户输入并启动新的 Turn。
     *
     * @param threadId 目标 Thread 标识
     * @param message 保持原始空白的用户输入
     * @return STARTED 异步提交回执
     */
    public SubmissionReceipt submitTurn(UUID threadId, String message) {
        // Start 与 Steer 必须共享同一个 RunTurnCommand 输入边界；先构造命令可以确保
        // 超限或空白输入在读取 Thread、创建 Turn 或写入 Steer Inbox 之前稳定失败。
        RunTurnCommand command = new RunTurnCommand(threadId, message);
        // Thread 存在性由 Runtime 命令边界统一校验。Facade 不再先查询一次，避免正常
        // 提交在进入 Submission Loop 前产生两次相同读取，也避免两个边界给出不同错误。
        return agentRuntime.submitTurn(command);
    }

    /**
     * 向调用方预期的活动 Turn 显式追加 Steer 输入。
     *
     * @param threadId 目标 Thread
     * @param expectedTurnId 调用方观察到的活动 Turn
     * @param messageId 可选客户端幂等消息标识
     * @param message 用户输入
     * @return STEERED 提交回执
     */
    public SubmissionReceipt steerTurn(
            UUID threadId,
            UUID expectedTurnId,
            UUID messageId,
            String message
    ) {
        SteerTurnCommand command = new SteerTurnCommand(
                threadId,
                expectedTurnId,
                messageId == null ? UUID.randomUUID() : messageId,
                message
        );
        return agentRuntime.steerTurn(command);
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
