package dev.infinityagent.controlplane.appserver;

import dev.infinityagent.appserver.protocol.AgentItemView;
import dev.infinityagent.appserver.protocol.ApprovalDecisionParams;
import dev.infinityagent.appserver.protocol.ApprovalView;
import dev.infinityagent.appserver.protocol.ModelCapabilitiesView;
import dev.infinityagent.appserver.protocol.ModelView;
import dev.infinityagent.appserver.protocol.PermissionView;
import dev.infinityagent.appserver.protocol.SubmissionView;
import dev.infinityagent.appserver.protocol.ThreadStartParams;
import dev.infinityagent.appserver.protocol.ThreadView;
import dev.infinityagent.appserver.protocol.TurnInterruptParams;
import dev.infinityagent.appserver.protocol.TurnStartParams;
import dev.infinityagent.appserver.protocol.TurnSteerParams;
import dev.infinityagent.appserver.protocol.TurnView;
import dev.infinityagent.appserver.spi.AppServerBackend;
import dev.infinityagent.controlplane.application.AgentFacade;
import dev.infinityagent.controlplane.approval.ApprovalApplicationService;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.transcript.AgentItem;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.policy.approval.ApprovalOutcome;
import dev.infinityagent.policy.approval.ApprovalRequest;
import dev.infinityagent.policy.approval.ApprovalScope;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.info.ModelInfoCatalog;
import dev.infinityagent.runtime.submission.SubmissionReceipt;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 把 App Server 协议操作映射到现有控制面应用服务。
 *
 * <p>该适配器不绕过 Facade 的租户、治理和输入校验。协议对象与领域对象的转换集中在这里，
 * 防止客户端类型进入 Agent Runtime。</p>
 */
public final class ControlPlaneAppServerBackend implements AppServerBackend {
    private final AgentFacade facade;
    private final ApprovalApplicationService approvalService;
    private final ModelInfoCatalog modelInfoCatalog;

    /** 创建控制面协议适配器。 */
    public ControlPlaneAppServerBackend(
            AgentFacade facade,
            ApprovalApplicationService approvalService,
            ModelInfoCatalog modelInfoCatalog
    ) {
        this.facade = Objects.requireNonNull(facade, "facade 不能为空");
        this.approvalService = Objects.requireNonNull(
                approvalService,
                "approvalService 不能为空"
        );
        this.modelInfoCatalog = Objects.requireNonNull(
                modelInfoCatalog,
                "modelInfoCatalog 不能为空"
        );
    }

    /**
     * 返回当前节点已经启用的脱敏模型目录。
     *
     * <p>这里只投影客户端选择所需的协议和能力开关，明确排除基础指令、端点、
     * API Key 与路由指纹。</p>
     */
    @Override
    public List<ModelView> listModels() {
        return modelInfoCatalog.list().stream()
                .map(ControlPlaneAppServerBackend::modelView)
                .toList();
    }

    /** 创建 Thread 并返回客户端投影。 */
    @Override
    public ThreadView startThread(ThreadStartParams params) {
        return threadView(facade.createThread(
                params.providerId(),
                params.modelId(),
                params.workspaceId(),
                params.workingDirectory()
        ));
    }

    /** 读取 Thread 并返回客户端投影。 */
    @Override
    public ThreadView readThread(UUID threadId) {
        return threadView(facade.getThread(threadId));
    }

    /** 返回当前租户最近 Thread。 */
    @Override
    public List<ThreadView> listThreads(int limit) {
        return facade.listThreads(limit).stream().map(ControlPlaneAppServerBackend::threadView).toList();
    }

    /** 返回客户端可恢复的最近 Turn。 */
    @Override
    public List<TurnView> listTurns(UUID threadId, int limit) {
        return facade.listTurns(threadId, limit).stream()
                .map(ControlPlaneAppServerBackend::turnView)
                .toList();
    }

    /** 返回游标后的客户端安全 Item。 */
    @Override
    public List<AgentItemView> listItems(UUID threadId, long afterExclusive, int limit) {
        return facade.listItemsAfter(threadId, afterExclusive, limit).stream()
                .map(ControlPlaneAppServerBackend::itemView)
                .toList();
    }

    /** 返回客户端首次打开会话时需要的最近 Item。 */
    @Override
    public List<AgentItemView> listRecentItems(UUID threadId, int limit) {
        return facade.listRecentItems(threadId, limit).stream()
                .map(ControlPlaneAppServerBackend::itemView)
                .toList();
    }

    /** 提交普通 Turn。 */
    @Override
    public SubmissionView startTurn(TurnStartParams params) {
        return submissionView(facade.submitTurn(params.threadId(), params.text()));
    }

    /** 提交带 expectedTurnId 围栏的 Steer。 */
    @Override
    public SubmissionView steerTurn(TurnSteerParams params) {
        return submissionView(facade.steerTurn(
                params.threadId(),
                params.expectedTurnId(),
                params.messageId(),
                params.text()
        ));
    }

    /** 中断客户端最后观察到的活动 Turn。 */
    @Override
    public boolean interruptTurn(TurnInterruptParams params) {
        return facade.interruptTurn(params.threadId(), params.turnId());
    }

    /** 仅返回仍处于 WAITING_APPROVAL 的请求。 */
    @Override
    public Optional<ApprovalView> findApproval(UUID requestId) {
        return approvalService.findRequest(requestId)
                .filter(request -> facade.getTask(request.taskId()).status()
                        == TaskStatus.WAITING_APPROVAL)
                .map(ControlPlaneAppServerBackend::approvalView);
    }

    /** 原子提交审批并返回不含敏感载荷的结果摘要。 */
    @Override
    public Object decideApproval(
            UUID requestId,
            int expectedTaskAttempt,
            ApprovalDecisionParams decision
    ) {
        ApprovalOutcome outcome = ApprovalOutcome.valueOf(decision.outcome());
        ApprovalScope scope = ApprovalScope.valueOf(decision.scope());
        var result = approvalService.decide(
                requestId,
                expectedTaskAttempt,
                outcome,
                scope,
                "windows-client"
        );
        return Map.of(
                "status", result.decisionResult().status().name(),
                "resumeDisposition", result.resumeDisposition().name()
        );
    }

    /** 转换 Thread 领域对象。 */
    private static ThreadView threadView(AgentThread thread) {
        return new ThreadView(
                thread.id(),
                thread.modelRef().providerId(),
                thread.modelRef().modelId(),
                thread.workspaceRef().workspaceId(),
                thread.workspaceRef().workingDirectory(),
                thread.status().name(),
                thread.version()
        );
    }

    /** 把内部模型信息转换为不含敏感配置的客户端目录项。 */
    private static ModelView modelView(ModelInfo info) {
        return new ModelView(
                info.modelRef().providerId(),
                info.modelRef().modelId(),
                info.protocol().name(),
                new ModelCapabilitiesView(
                        info.capabilities().functionTools(),
                        info.capabilities().parallelToolCalls(),
                        info.capabilities().strictToolSchema(),
                        info.capabilities().reasoningStateReplay()
                )
        );
    }

    /** 转换持久化 Item。 */
    private static AgentItemView itemView(AgentItem item) {
        return new AgentItemView(
                item.sequence(),
                item.publicId(),
                item.threadId(),
                item.turnId(),
                item.taskId(),
                item.stepId(),
                item.type().name(),
                item.payload(),
                item.createdAt()
        );
    }

    /** 转换授权客户端可见的 Turn 正文与状态。 */
    private static TurnView turnView(AgentTurn turn) {
        return new TurnView(
                turn.id(),
                turn.threadId(),
                turn.sequence(),
                turn.status().name(),
                turn.inputKind().name(),
                turn.userInput(),
                turn.createdAt(),
                turn.updatedAt()
        );
    }

    /** 转换 Runtime 提交回执。 */
    private static SubmissionView submissionView(SubmissionReceipt receipt) {
        return new SubmissionView(
                receipt.submissionId(),
                receipt.threadId(),
                receipt.turnId(),
                receipt.taskId(),
                receipt.disposition().name()
        );
    }

    /** 转换不含原始工具参数的审批摘要。 */
    private static ApprovalView approvalView(ApprovalRequest request) {
        return new ApprovalView(
                request.id(),
                request.threadId(),
                request.turnId(),
                request.taskId(),
                request.taskAttempt(),
                request.toolName(),
                request.requirement().userVisibleSummary(),
                request.requirement().suggestedScope().name(),
                request.requirement().permissions().stream()
                        .map(permission -> new PermissionView(
                                permission.kind().name(),
                                permission.action(),
                                permission.resource()
                        ))
                        .toList(),
                request.createdAt()
        );
    }
}
