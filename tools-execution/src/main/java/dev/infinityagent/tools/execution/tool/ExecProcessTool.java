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
import dev.infinityagent.execution.process.ProcessExecutionRequest;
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
import dev.infinityagent.tools.execution.patch.PatchPathGuard;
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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 在独立 Worker 的 Sandbox 中执行一个结构化程序和参数数组。
 *
 * <p>该工具对应 Codex Unified Exec 的首次进程启动语义。它不接受 Shell 脚本，
 * 不在 Control Plane 使用 ProcessBuilder，也不自行绕过 Policy 或 Approval。</p>
 */
public final class ExecProcessTool implements AgentTool, ToolAuthorizationPlanner {
    private static final Duration TOOL_TIMEOUT = Duration.ofMinutes(10);
    private static final ToolDefinition DEFINITION = new ToolDefinition(
            "exec_process",
            "在隔离沙箱中以参数数组启动一个进程。命令不会经过 Shell 解释器。",
            """
            {"type":"object","required":["program"],"properties":{
              "program":{"type":"string"},
              "arguments":{"type":"array","items":{"type":"string"}},
              "workingDirectory":{"type":"string"},
              "stdin":{"type":"string"}
            },"additionalProperties":false}
            """.replaceAll("\\s+", ""),
            ToolSideEffect.PROCESS_EXECUTION,
            ToolRisk.HIGH,
            ToolParallelism.EXCLUSIVE,
            ToolIdempotency.NON_IDEMPOTENT,
            TOOL_TIMEOUT
    );

    private final JsonMapper jsonMapper;
    private final ThreadWorkspaceResolver workspaceResolver;
    private final SandboxProfileResolver sandboxProfileResolver;
    private final ExecutionGateway executionGateway;
    private final ExecutionIdentityFactory identityFactory;
    private final PatchPathGuard pathGuard;
    private final TurnDiffTracker turnDiffTracker;
    private final InfinityLogger logger;

    /**
     * 创建仅用于既有独立测试兼容的受控进程工具。
     *
     * <p>该构造器创建工具私有的 Tracker，无法与补丁工具共享状态。生产组合必须使用
     * 五参数构造器。</p>
     *
     * @param jsonMapper Jackson 3 映射器
     * @param workspaceResolver Thread 工作区解析器
     * @param sandboxProfileResolver 可信沙箱配置解析器
     * @param executionGateway 独立 Worker 执行网关
     */
    @Deprecated(forRemoval = false)
    public ExecProcessTool(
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
     * 创建能够使 Turn 级差异在非精确写边界失效的受控进程工具。
     *
     * <p>组合根必须把同一个 {@link TurnDiffTracker} 同时注入本工具、{@link ApplyPatchTool}
     * 和差异查询入口。四参数构造器仅保留既有测试兼容性。</p>
     *
     * @param jsonMapper Jackson 3 映射器
     * @param workspaceResolver Thread 工作区解析器
     * @param sandboxProfileResolver 可信沙箱配置解析器
     * @param executionGateway 独立 Worker 执行网关
     * @param turnDiffTracker Turn 级精确文件差异追踪器
     */
    public ExecProcessTool(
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
        this.identityFactory = new ExecutionIdentityFactory();
        this.pathGuard = new PatchPathGuard();
        this.logger = InfinityLogger.getLogger(ExecProcessTool.class);
    }

    /** @return exec_process 工具定义 */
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
     * 解析真实程序和工作目录，为 Policy 生成命令级动态权限。
     */
    @Override
    public ToolAuthorizationRequest planAuthorization(ToolCall call, ToolContext context) {
        ExecutionToolArguments arguments = new ExecutionToolArguments(jsonMapper, call.argumentsJson());
        WorkspaceDescriptor workspace = workspaceResolver.resolve(context.threadId());
        String workingDirectory = resolveWorkingDirectory(
                workspace,
                arguments.string("workingDirectory", ".")
        );
        String program = arguments.requiredString("program");
        SandboxProfile profile = sandboxProfileResolver.resolve(ExecutionKind.PROCESS);
        String argumentsHash = AuthorizationHashing.sha256(call.argumentsJson());
        String commandKey = AuthorizationHashing.sha256(
                program + "\n" + String.join("\n", arguments.stringArray("arguments"))
        );
        return new ToolAuthorizationRequest(
                DEFINITION,
                call,
                context,
                ToolRisk.HIGH,
                List.of(new RequestedPermission(
                        PermissionKind.PROCESS_EXECUTION,
                        "execute",
                        workspace.workspaceId() + ":/" + workingDirectory + ":" + program
                )),
                List.of(new ApprovalKey("sandbox-command", commandKey)),
                true,
                argumentsHash,
                profile.fingerprint(),
                "在隔离沙箱中运行程序：" + program
        );
    }

    /**
     * 解析参数、派发独立 Worker，并把确定终态转换为模型可见结果。
     *
     * @param call 模型工具调用
     * @param context Runtime 工具上下文
     * @return 有界进程输出或标准化失败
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
            String workingDirectory = resolveWorkingDirectory(
                    workspace,
                    arguments.string("workingDirectory", ".")
            );
            SandboxProfile profile = sandboxProfileResolver.resolve(ExecutionKind.PROCESS);
            identity = identityFactory.create(call, context);
            executionId = identity.executionId();
            ProcessExecutionRequest request = new ProcessExecutionRequest(
                    identity,
                    workspace.workspaceId(),
                    workingDirectory,
                    profile,
                    TOOL_TIMEOUT,
                    arguments.requiredString("program"),
                    arguments.stringArray("arguments"),
                    Map.of(),
                    arguments.string("stdin", "").getBytes(StandardCharsets.UTF_8)
            );

            // 上层 Runtime 在进入 AgentTool.execute 前已经保守地把账本推进到 RUNNING。
            // Worker 回执只确认确定性 executionId 已被接收；若这里失联，恢复必须查询或
            // 对账，不能因为尚未看到回执就断言外部副作用没有发生。
            dispatchAttempted = true;
            executionGateway.dispatch(request);

            // 任意进程都可能通过编译器、脚本或测试修改工作区，而当前进程结果没有逐文件 Delta。
            // 派发边界一旦跨过就必须使本轮差异失效，不能继续展示此前 apply_patch 的不完整结果。
            turnDiffTracker.invalidate(identity, TurnDiffInvalidationReason.UNTRACKED_PROCESS_WRITE);
            logger.info("infinity.agent.execution.process.dispatched", logContext, "executionId=" + executionId);
            ExecutionResult result = executionGateway.await(
                    executionId,
                    TOOL_TIMEOUT.plusSeconds(10),
                    context.cancellationSignal()
            );
            return toToolResult(call.callId(), result);
        } catch (CancellationRequestedException cancelled) {
            invalidateAttemptedProcess(dispatchAttempted, identity);
            requestInterrupt(executionId, logContext);
            return ToolResult.cancelled(call.callId(), "进程执行已取消");
        } catch (WorkspaceAccessException | IllegalArgumentException invalid) {
            return ToolResult.modelVisibleFailure(call.callId(), "INVALID_ARGUMENTS", invalid.getMessage());
        } catch (ExecutionGatewayException gatewayFailure) {
            invalidateAttemptedProcess(dispatchAttempted, identity);
            if (gatewayFailure.failureKind() == ExecutionFailureKind.CANCELLED) {
                return ToolResult.cancelled(call.callId(), "进程执行已取消");
            }
            logger.error("infinity.agent.execution.process.gateway_failed", logContext, gatewayFailure);
            throw new ToolExecutionException(
                    ToolFailureKind.FATAL,
                    gatewayFailure.failureCode(),
                    "独立执行 Worker 调用失败",
                    gatewayFailure
            );
        }
    }

    /**
     * 派发调用没有正常返回时仍可能已经到达 Worker，因此采用保守失效而不是猜测没有副作用。
     */
    private void invalidateAttemptedProcess(boolean dispatchAttempted, ExecutionIdentity identity) {
        if (dispatchAttempted && identity != null) {
            turnDiffTracker.invalidate(identity, TurnDiffInvalidationReason.UNTRACKED_PROCESS_WRITE);
        }
    }

    /**
     * 把 Worker 终态映射成模型可见输出；UNKNOWN 必须上抛触发对账而不是让模型重试。
     */
    private static ToolResult toToolResult(String callId, ExecutionResult result) {
        if (result.status() == ExecutionStatus.SUCCEEDED) {
            String output = result.stdoutPreview();
            if (!result.stderrPreview().isBlank()) {
                output = output + (output.isBlank() ? "" : "\n") + result.stderrPreview();
            }
            if (result.stdoutTruncated() || result.stderrTruncated()) {
                output += "\n[输出已按沙箱预算截断]";
            }
            return ToolResult.success(callId, output);
        }
        if (result.status() == ExecutionStatus.CANCELLED) {
            return ToolResult.cancelled(callId, "进程执行已取消");
        }
        if (result.status() == ExecutionStatus.UNKNOWN) {
            throw new ToolExecutionException(
                    ToolFailureKind.FATAL,
                    "EXECUTION_OUTCOME_UNKNOWN",
                    "无法确定进程副作用，需要执行对账"
            );
        }
        return ToolResult.modelVisibleFailure(
                callId,
                result.failureCode() == null ? "PROCESS_FAILED" : result.failureCode(),
                result.stderrPreview().isBlank() ? "沙箱进程执行失败" : result.stderrPreview()
        );
    }

    /**
     * 把模型相对目录转换成工作区根目录相对值，并复用写路径的安全校验。
     */
    private String resolveWorkingDirectory(WorkspaceDescriptor workspace, String input) {
        Path target = pathGuard.resolve(workspace, input);
        if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("workingDirectory 不存在或不是目录");
        }
        String relative = workspace.root().relativize(target).toString().replace('\\', '/');
        return relative.isBlank() ? "." : relative;
    }

    /**
     * 取消发生时只发送协作式中断；强制终止由 Harness 宽限期策略负责。
     */
    private void requestInterrupt(String executionId, AgentLogContext context) {
        if (executionId == null) {
            return;
        }
        try {
            executionGateway.control(executionId, ExecutionControl.INTERRUPT);
        } catch (RuntimeException controlFailure) {
            logger.error("infinity.agent.execution.process.interrupt_failed", context, controlFailure);
        }
    }
}
