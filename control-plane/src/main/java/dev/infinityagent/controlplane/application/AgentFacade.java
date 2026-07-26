package dev.infinityagent.controlplane.application;

import dev.infinityagent.controlplane.api.error.TaskNotFoundException;
import dev.infinityagent.controlplane.api.error.ModelNotRegisteredException;
import dev.infinityagent.controlplane.workspace.WorkspaceBindingService;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.governance.InMemoryGovernanceStore;
import dev.infinityagent.governance.GovernancePolicy;
import dev.infinityagent.governance.ProductionGovernance;
import dev.infinityagent.governance.TenantContext;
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
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 为 HTTP 控制器提供稳定的应用服务边界。
 */
@Service
public class AgentFacade {
    private static final String REVIEW_RUBRIC = """
            <review-task>
            你是独立审查者。只报告由当前变更引入、可以采取行动的问题。
            每个发现必须说明严重级别、证据位置、触发条件和影响；若没有发现则明确说明。
            你不能修改文件、访问网络、派生子代理或执行产生副作用的工具。
            </review-task>
            """;
    private final AgentStateStore stateStore;
    private final AgentRuntime agentRuntime;
    private final WorkspaceBindingService workspaceBindingService;
    private final ModelInfoCatalog modelInfoCatalog;
    private final Clock clock;
    private final ProductionGovernance governance;
    /**
     * 创建控制面应用服务，并注入状态存储、Runtime、精确模型目录和统一时钟。
     *
     * @param stateStore 持久化状态存储
     * @param agentRuntime Agent Runtime 入口
     * @param workspaceBindingService Thread 工作区绑定服务
     * @param modelInfoCatalog 精确模型准入与能力目录
     * @param clock 统一时钟
     * @param governance 租户配额和成本治理
     */
    @Autowired
    public AgentFacade(
            AgentStateStore stateStore,
            AgentRuntime agentRuntime,
            WorkspaceBindingService workspaceBindingService,
            ModelInfoCatalog modelInfoCatalog,
            Clock clock,
            ProductionGovernance governance
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.agentRuntime = Objects.requireNonNull(agentRuntime, "agentRuntime must not be null");
        this.workspaceBindingService = Objects.requireNonNull(
                workspaceBindingService,
                "workspaceBindingService must not be null"
        );
        this.modelInfoCatalog = Objects.requireNonNull(modelInfoCatalog, "modelInfoCatalog 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.governance = Objects.requireNonNull(governance, "governance 不能为空");
    }

    /**
     * 创建使用单租户开发治理的兼容门面，供不启动 Spring 的既有模块测试使用。
     */
    public AgentFacade(
            AgentStateStore stateStore,
            AgentRuntime agentRuntime,
            WorkspaceBindingService workspaceBindingService,
            ModelInfoCatalog modelInfoCatalog,
            Clock clock
    ) {
        this(
                stateStore,
                agentRuntime,
                workspaceBindingService,
                modelInfoCatalog,
                clock,
                new ProductionGovernance(
                        new InMemoryGovernanceStore(),
                        GovernancePolicy.developmentDefaults(),
                        clock
                )
        );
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
                TenantContext.current(),
                modelRef,
                workspaceRef,
                clock.instant()
        );
    }
    /**
     * 查询 Agent Thread，不存在时抛出业务异常。
     */
    public AgentThread getThread(UUID threadId) {
        AgentThread thread = stateStore.findThread(threadId)
                .orElseThrow(() -> new AgentThreadNotFoundException(threadId));
        requireTenant(thread);
        return thread;
    }

    /**
     * 返回当前租户最近活动的有界 Thread 集合。
     *
     * @param limit 最大返回数量
     * @return 最近 Thread
     */
    public List<AgentThread> listThreads(int limit) {
        return stateStore.listThreads(TenantContext.current(), limit);
    }
    /**
     * 查询 Agent Task，不存在时抛出业务异常。
     */
    public AgentTask getTask(UUID taskId) {
        AgentTask task = stateStore.findTask(taskId)
                .orElseThrow(() -> new TaskNotFoundException(taskId));
        requireTenant(stateStore.findThread(task.threadId())
                .orElseThrow(() -> new AgentThreadNotFoundException(task.threadId())));
        return task;
    }
    /**
     * 查询指定 Thread 的追加式生命周期事件。
     */
    public List<AgentItem> listItems(UUID threadId) {
        getThread(threadId);
        return stateStore.listItems(threadId);
    }

    /**
     * 返回授权 Thread 最近的 Turn。
     *
     * @param threadId Thread 标识
     * @param limit 最大返回数量
     * @return 从旧到新排列的 Turn
     */
    public List<AgentTurn> listTurns(UUID threadId, int limit) {
        getThread(threadId);
        return stateStore.listTurns(threadId, limit);
    }

    /**
     * 从指定排他游标之后读取有界 Item 页面。
     *
     * @param threadId Thread 标识
     * @param afterExclusive 排他 sequence 游标
     * @param limit 最大返回数量
     * @return 按 sequence 升序排列的 Item
     */
    public List<AgentItem> listItemsAfter(UUID threadId, long afterExclusive, int limit) {
        getThread(threadId);
        if (afterExclusive < 0 || limit < 1 || limit > 500) {
            throw new IllegalArgumentException("Item 游标或页大小不合法");
        }
        return stateStore.listItemsAfter(threadId, afterExclusive, limit);
    }

    /**
     * 返回授权 Thread 最近的有界 Item。
     *
     * @param threadId Thread 标识
     * @param limit 最大返回数量
     * @return 最近 Item
     */
    public List<AgentItem> listRecentItems(UUID threadId, int limit) {
        getThread(threadId);
        return stateStore.listRecentItems(threadId, limit);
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
        // Facade 必须先读取 Thread 完成租户授权和治理准入；Runtime 随后重读聚合以裁决
        // Active Turn。这两个检查属于不同信任边界，不应为减少一次读取而跳过任一边界。
        return submitCommand(getThread(threadId), command);
    }

    /**
     * 启动只读、无网络且不能派生子代理的独立 ReviewTask。
     *
     * @param threadId 目标 Thread
     * @param scope 审查范围或补充要求
     * @return Review Task 提交回执
     */
    public SubmissionReceipt submitReview(UUID threadId, String scope) {
        AgentThread thread = getThread(threadId);
        String normalizedScope = scope == null || scope.isBlank()
                ? "审查当前工作区相对于基线的全部变更。"
                : scope;
        RunTurnCommand command = RunTurnCommand.review(
                threadId,
                REVIEW_RUBRIC + "\n<review-scope>\n"
                        + normalizedScope
                        + "\n</review-scope>"
        );
        return submitCommand(thread, command);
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
        getThread(threadId);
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
     * 使用 Thread 与 Turn 双围栏中断当前活动任务。
     *
     * <p>客户端不能只凭一个可能过期的 Task ID 中断后台工作；活动任务必须同时属于目标 Thread
     * 和客户端最后观察到的 Turn。</p>
     */
    public boolean interruptTurn(UUID threadId, UUID expectedTurnId) {
        getThread(threadId);
        AgentTask active = stateStore.findActiveTaskForThread(threadId)
                .orElseThrow(() -> new IllegalStateException(
                        "当前 Thread 没有可中断的活动任务"
                ));
        if (!active.turnId().equals(expectedTurnId)) {
            throw new IllegalStateException("客户端 Turn 已经过期");
        }
        return agentRuntime.interruptTask(active.id());
    }
    /**
     * 扫描租约失效的任务，并执行恢复或人工对账决策。
     */
    public List<UUID> recoverAbandonedTasks() {
        return agentRuntime.recoverAbandonedTasks().stream()
                .map(TaskHandle::taskId)
                .toList();
    }

    /**
     * 在治理租约保护下提交一个已经完成输入校验的 Runtime 命令。
     */
    private SubmissionReceipt submitCommand(AgentThread thread, RunTurnCommand command) {
        governance.admitTask(thread.tenantRef(), command.taskId());
        try {
            SubmissionReceipt receipt = agentRuntime.submitTurn(command);
            // 配额租约必须覆盖完整异步 Task 生命周期。这里的回调只释放治理租约，
            // 不参与 Task 终态裁决，也不会改变调用方看到的完成结果。
            receipt.taskHandle().completion().whenComplete((result, failure) ->
                    governance.releaseTask(thread.tenantRef(), command.taskId())
            );
            return receipt;
        } catch (RuntimeException failure) {
            governance.releaseTask(thread.tenantRef(), command.taskId());
            throw failure;
        }
    }

    /**
     * 校验当前认证租户拥有目标 Thread。
     */
    private static void requireTenant(AgentThread thread) {
        TenantRef current = TenantContext.current();
        if (!thread.tenantRef().equals(current)) {
            // 不向调用方区分“对象存在但属于其他租户”和“不存在”，避免跨租户枚举。
            throw new SecurityException("目标 Agent Thread 不属于当前租户");
        }
    }
}
