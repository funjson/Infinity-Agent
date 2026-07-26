package dev.infinityagent.tools.execution.tool;

import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.execution.ExecutionGateway;
import dev.infinityagent.execution.ExecutionGatewayException;
import dev.infinityagent.execution.model.ExecutionControl;
import dev.infinityagent.execution.model.ExecutionFailureKind;
import dev.infinityagent.execution.model.ExecutionIdentity;
import dev.infinityagent.execution.model.ExecutionKind;
import dev.infinityagent.execution.model.ExecutionResult;
import dev.infinityagent.execution.model.ExecutionStatus;
import dev.infinityagent.execution.patch.PatchExecutionRequest;
import dev.infinityagent.execution.patch.PatchFileMutation;
import dev.infinityagent.execution.sandbox.SandboxProfile;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.policy.approval.ApprovalKey;
import dev.infinityagent.policy.authorization.PermissionKind;
import dev.infinityagent.policy.authorization.RequestedPermission;
import dev.infinityagent.policy.authorization.ToolAuthorizationPlanner;
import dev.infinityagent.policy.authorization.ToolAuthorizationRequest;
import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;
import dev.infinityagent.tool.exception.ToolExecutionException;
import dev.infinityagent.tool.exception.ToolFailureKind;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.execution.ToolResult;
import dev.infinityagent.tools.execution.patch.CodexPatchParser;
import dev.infinityagent.tools.execution.patch.ParsedPatch;
import dev.infinityagent.tools.execution.diff.TurnDiffInvalidationReason;
import dev.infinityagent.tools.execution.diff.TurnDiffTracker;
import dev.infinityagent.tools.execution.support.ExecutionIdentityFactory;
import dev.infinityagent.tools.execution.support.ExecutionToolArguments;
import dev.infinityagent.tools.execution.support.AuthorizationHashing;
import dev.infinityagent.tools.execution.support.SandboxProfileResolver;
import dev.infinityagent.workspace.model.ThreadWorkspaceResolver;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import dev.infinityagent.workspace.path.WorkspaceAccessException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Objects;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 解析并通过独立 Worker 应用 Codex 风格文件补丁。
 *
 * <p>控制面阶段只读取旧文件、验证所有路径并计算精确变化。实际写入只能通过
 * {@link ExecutionGateway} 进入沙箱，Worker 还必须复核旧内容哈希。</p>
 */
public final class ApplyPatchTool implements AgentTool, ToolAuthorizationPlanner {
    private static final Duration TOOL_TIMEOUT = Duration.ofMinutes(5);
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "apply_patch",
            "使用 *** Begin Patch / Add File / Update File / Delete File 格式修改工作区文件。",
            """
            {"type":"object","required":["patch"],"properties":{
              "patch":{"type":"string"}
            },"additionalProperties":false}
            """.replaceAll("\\s+", ""),
            ToolSideEffect.WORKSPACE_WRITE,
            ToolRisk.MEDIUM,
            ToolParallelism.EXCLUSIVE,
            ToolIdempotency.NON_IDEMPOTENT,
            TOOL_TIMEOUT
    );

    private final JsonMapper jsonMapper;
    private final ThreadWorkspaceResolver workspaceResolver;
    private final SandboxProfileResolver sandboxProfileResolver;
    private final ExecutionGateway executionGateway;
    private final CodexPatchParser patchParser;
    private final ExecutionIdentityFactory identityFactory;
    private final TurnDiffTracker turnDiffTracker;
    private final InfinityLogger logger;

    /**
     * 创建仅用于既有独立测试兼容的 Apply Patch 工具。
     *
     * <p>该构造器创建工具私有的 Tracker，无法与进程工具共享失效状态。生产组合必须使用
     * 五参数构造器并注入组合根管理的共享实例。</p>
     *
     * @param jsonMapper Jackson 3 映射器
     * @param workspaceResolver Thread 工作区解析器
     * @param sandboxProfileResolver 可信沙箱配置解析器
     * @param executionGateway 独立 Worker 网关
     */
    @Deprecated(forRemoval = false)
    public ApplyPatchTool(
            JsonMapper jsonMapper,
            ThreadWorkspaceResolver workspaceResolver,
            SandboxProfileResolver sandboxProfileResolver,
            ExecutionGateway executionGateway
    ) {
        this(
                jsonMapper,
                workspaceResolver,
                sandboxProfileResolver,
                executionGateway,
                new TurnDiffTracker()
        );
    }

    /**
     * 创建能够参与 Turn 级净差异聚合的 Apply Patch 工具。
     *
     * <p>组合根必须把同一个 {@link TurnDiffTracker} 同时注入本工具、{@link ExecProcessTool}
     * 和最终差异查询入口。四参数构造器仅用于兼容既有独立测试，不能用于生产组合。</p>
     *
     * @param jsonMapper Jackson 3 映射器
     * @param workspaceResolver Thread 工作区解析器
     * @param sandboxProfileResolver 可信沙箱配置解析器
     * @param executionGateway 独立 Worker 网关
     * @param turnDiffTracker Turn 级精确文件差异追踪器
     */
    public ApplyPatchTool(
            JsonMapper jsonMapper,
            ThreadWorkspaceResolver workspaceResolver,
            SandboxProfileResolver sandboxProfileResolver,
            ExecutionGateway executionGateway,
            TurnDiffTracker turnDiffTracker
    ) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
        this.workspaceResolver = Objects.requireNonNull(workspaceResolver, "workspaceResolver 不能为空");
        this.sandboxProfileResolver = Objects.requireNonNull(
                sandboxProfileResolver,
                "sandboxProfileResolver 不能为空"
        );
        this.executionGateway = Objects.requireNonNull(executionGateway, "executionGateway 不能为空");
        this.turnDiffTracker = Objects.requireNonNull(turnDiffTracker, "turnDiffTracker 不能为空");
        this.patchParser = new CodexPatchParser();
        this.identityFactory = new ExecutionIdentityFactory();
        this.logger = InfinityLogger.getLogger(ApplyPatchTool.class);
    }

    /** @return apply_patch 工具定义 */
    @Override
    public ToolDefinition definition() {
        return DEFINITION;
    }

    /** @return 本 Planner 对应的工具名称 */
    @Override
    public String toolName() {
        return DEFINITION.name();
    }

    /**
     * 解析所有 Patch 路径并生成路径级动态写权限和审批键。
     */
    @Override
    public ToolAuthorizationRequest planAuthorization(ToolCall call, ToolContext context) {
        ExecutionToolArguments arguments = new ExecutionToolArguments(jsonMapper, call.argumentsJson());
        WorkspaceDescriptor workspace = workspaceResolver.resolve(context.threadId());
        ParsedPatch parsed = patchParser.parse(arguments.requiredString("patch"), workspace);
        SandboxProfile profile = sandboxProfileResolver.resolve(ExecutionKind.APPLY_PATCH);
        List<RequestedPermission> permissions = parsed.mutations().stream()
                .map(mutation -> new RequestedPermission(
                        PermissionKind.WORKSPACE_WRITE,
                        mutation.kind().name().toLowerCase(java.util.Locale.ROOT),
                        workspace.workspaceId() + ":/" + mutation.effectivePath()
                ))
                .toList();
        List<ApprovalKey> approvalKeys = parsed.mutations().stream()
                .map(mutation -> new ApprovalKey(
                        "workspace-path",
                        workspace.workspaceId() + ":/" + mutation.effectivePath()
                ))
                .toList();
        ToolRisk effectiveRisk = parsed.mutations().stream()
                .anyMatch(mutation -> mutation.kind() == dev.infinityagent.execution.patch.PatchChangeKind.DELETE)
                ? ToolRisk.HIGH
                : ToolRisk.MEDIUM;
        String summaryPaths = parsed.mutations().stream()
                .map(PatchFileMutation::effectivePath)
                .limit(5)
                .collect(Collectors.joining(", "));
        return new ToolAuthorizationRequest(
                DEFINITION,
                call,
                context,
                effectiveRisk,
                permissions,
                approvalKeys,
                effectiveRisk == ToolRisk.HIGH,
                AuthorizationHashing.sha256(call.argumentsJson()),
                profile.fingerprint(),
                "修改工作区文件：" + summaryPaths
        );
    }

    /**
     * 解析全部变化后一次性派发，并且只接受 Worker 返回的精确已应用变化。
     *
     * @param call 模型工具调用
     * @param context Runtime 工具上下文
     * @return 已修改路径摘要或模型可见错误
     */
    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        Objects.requireNonNull(call, "call 不能为空");
        Objects.requireNonNull(context, "context 不能为空");
        String executionId = null;
        ExecutionIdentity identity = null;
        boolean dispatchAttempted = false;
        AgentLogContext logContext = AgentLogContext.task(
                context.threadId(),
                context.turnId(),
                context.taskId()
        ).withStep(context.stepId()).withToolCall(call.callId());
        try {
            context.cancellationSignal().throwIfCancellationRequested();
            ExecutionToolArguments arguments = new ExecutionToolArguments(jsonMapper, call.argumentsJson());
            WorkspaceDescriptor workspace = workspaceResolver.resolve(context.threadId());
            ParsedPatch parsed = patchParser.parse(arguments.requiredString("patch"), workspace);
            SandboxProfile profile = sandboxProfileResolver.resolve(ExecutionKind.APPLY_PATCH);
            identity = identityFactory.create(call, context);
            executionId = identity.executionId();
            String workingDirectory = workspace.root()
                    .relativize(workspace.currentDirectory())
                    .toString()
                    .replace('\\', '/');
            if (workingDirectory.isBlank()) {
                workingDirectory = ".";
            }
            PatchExecutionRequest request = new PatchExecutionRequest(
                    identity,
                    workspace.workspaceId(),
                    workingDirectory,
                    profile,
                    TOOL_TIMEOUT,
                    parsed.sourceSha256(),
                    parsed.mutations()
            );

            // Patch 已在控制面完成只读解析；这里只把确定操作派发给隔离 Worker。
            dispatchAttempted = true;
            executionGateway.dispatch(request);
            logger.info(
                    "infinity.agent.execution.patch.dispatched",
                    logContext,
                    "executionId=" + executionId + " fileCount=" + parsed.mutations().size()
            );
            ExecutionResult result = executionGateway.await(
                    executionId,
                    TOOL_TIMEOUT.plusSeconds(10),
                    context.cancellationSignal()
            );
            trackPatchOutcome(identity, result);
            return toToolResult(call.callId(), result);
        } catch (CancellationRequestedException cancelled) {
            invalidateUncertainPatch(dispatchAttempted, identity);
            requestInterrupt(executionId, logContext);
            return ToolResult.cancelled(call.callId(), "补丁执行已取消");
        } catch (WorkspaceAccessException | IllegalArgumentException invalid) {
            return ToolResult.modelVisibleFailure(call.callId(), "INVALID_PATCH", invalid.getMessage());
        } catch (ExecutionGatewayException gatewayFailure) {
            invalidateUncertainPatch(dispatchAttempted, identity);
            if (gatewayFailure.failureKind() == ExecutionFailureKind.CANCELLED) {
                return ToolResult.cancelled(call.callId(), "补丁执行已取消");
            }
            logger.error("infinity.agent.execution.patch.gateway_failed", logContext, gatewayFailure);
            throw new ToolExecutionException(
                    ToolFailureKind.FATAL,
                    gatewayFailure.failureCode(),
                    "独立补丁 Worker 调用失败",
                    gatewayFailure
            );
        }
    }

    /**
     * 只把成功且精确的 Worker Delta 纳入本轮差异；其他派发终态都会使差异失效。
     */
    private void trackPatchOutcome(ExecutionIdentity identity, ExecutionResult result) {
        if (result.status() == ExecutionStatus.SUCCEEDED && result.appliedPatchDelta() != null) {
            turnDiffTracker.track(identity, result.appliedPatchDelta());
            return;
        }
        turnDiffTracker.invalidate(identity, TurnDiffInvalidationReason.PATCH_OUTCOME_NOT_EXACT);
    }

    /**
     * 派发已经开始后发生取消或传输异常时，不能假定 Worker 没有写入工作区。
     */
    private void invalidateUncertainPatch(boolean dispatchAttempted, ExecutionIdentity identity) {
        if (dispatchAttempted && identity != null) {
            turnDiffTracker.invalidate(identity, TurnDiffInvalidationReason.PATCH_OUTCOME_NOT_EXACT);
        }
    }

    /**
     * 校验 Worker 的精确 Delta，并生成不包含文件正文的模型可见摘要。
     */
    private static ToolResult toToolResult(String callId, ExecutionResult result) {
        if (result.status() == ExecutionStatus.SUCCEEDED) {
            if (result.appliedPatchDelta() == null || !result.appliedPatchDelta().exact()) {
                throw new ToolExecutionException(
                        ToolFailureKind.FATAL,
                        "PATCH_DELTA_MISSING",
                        "Worker 未返回精确 AppliedPatchDelta"
                );
            }
            String paths = result.appliedPatchDelta().changes().stream()
                    .map(PatchFileMutation::effectivePath)
                    .collect(Collectors.joining(", "));
            return ToolResult.success(
                    callId,
                    "补丁已应用，共修改 " + result.appliedPatchDelta().changes().size() + " 个文件：" + paths
            );
        }
        if (result.status() == ExecutionStatus.CANCELLED) {
            return ToolResult.cancelled(callId, "补丁执行已取消");
        }
        if (result.status() == ExecutionStatus.UNKNOWN) {
            throw new ToolExecutionException(
                    ToolFailureKind.FATAL,
                    "PATCH_OUTCOME_UNKNOWN",
                    "无法确定补丁副作用，需要工作区对账"
            );
        }
        return ToolResult.modelVisibleFailure(
                callId,
                result.failureCode() == null ? "PATCH_FAILED" : result.failureCode(),
                result.stderrPreview().isBlank() ? "补丁未能应用" : result.stderrPreview()
        );
    }

    /**
     * 取消时只请求协作式中断，强制终止由 Harness 的宽限期负责。
     */
    private void requestInterrupt(String executionId, AgentLogContext context) {
        if (executionId == null) {
            return;
        }
        try {
            executionGateway.control(executionId, ExecutionControl.INTERRUPT);
        } catch (RuntimeException controlFailure) {
            logger.error("infinity.agent.execution.patch.interrupt_failed", context, controlFailure);
        }
    }
}
