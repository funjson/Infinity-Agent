package dev.infinityagent.worker.application;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.execution.ExecutionGateway;
import dev.infinityagent.execution.model.ExecutionControl;
import dev.infinityagent.execution.model.ExecutionIdentity;
import dev.infinityagent.execution.model.ExecutionReceipt;
import dev.infinityagent.execution.model.ExecutionResult;
import dev.infinityagent.execution.model.ExecutionStatusSnapshot;
import dev.infinityagent.execution.patch.PatchExecutionRequest;
import dev.infinityagent.execution.process.ProcessExecutionRequest;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.worker.sandbox.TrustedSandboxProfiles;

import java.time.Duration;
import java.util.Objects;

/**
 * 在 HTTP 层与 Docker 网关之间执行 Sandbox Profile 复核和安全日志记录。
 */
public final class WorkerExecutionService {
    private final ExecutionGateway executionGateway;
    private final TrustedSandboxProfiles trustedProfiles;
    private final InfinityLogger logger;

    /** 创建 Worker 应用服务。 */
    public WorkerExecutionService(
            ExecutionGateway executionGateway,
            TrustedSandboxProfiles trustedProfiles
    ) {
        this.executionGateway = Objects.requireNonNull(executionGateway, "executionGateway 不能为空");
        this.trustedProfiles = Objects.requireNonNull(trustedProfiles, "trustedProfiles 不能为空");
        this.logger = InfinityLogger.getLogger(WorkerExecutionService.class);
    }

    /** 复核 Profile 后幂等派发进程执行。 */
    public ExecutionReceipt dispatch(ProcessExecutionRequest request) {
        Objects.requireNonNull(request, "request 不能为空");
        trustedProfiles.verify(request.sandboxProfile());
        return accepted(executionGateway.dispatch(request), request.identity(), "PROCESS");
    }

    /** 复核 Profile 后幂等派发补丁执行。 */
    public ExecutionReceipt dispatch(PatchExecutionRequest request) {
        Objects.requireNonNull(request, "request 不能为空");
        trustedProfiles.verify(request.sandboxProfile());
        return accepted(executionGateway.dispatch(request), request.identity(), "APPLY_PATCH");
    }

    /** 查询执行状态。 */
    public ExecutionStatusSnapshot status(String executionId) {
        return executionGateway.status(executionId);
    }

    /** 在状态已经终结后读取结果。 */
    public ExecutionResult result(String executionId) {
        return executionGateway.await(executionId, Duration.ofSeconds(1), CancellationSignal.NONE);
    }

    /** 发送执行控制动作。 */
    public void control(String executionId, ExecutionControl control) {
        executionGateway.control(executionId, control);
    }

    /** 记录仅包含执行标识和类型的安全接收事件。 */
    private ExecutionReceipt accepted(
            ExecutionReceipt receipt,
            ExecutionIdentity identity,
            String kind
    ) {
        logger.info(
                "infinity.agent.worker.execution.accepted",
                logContext(identity),
                "executionId=" + receipt.executionId() + " kind=" + kind
        );
        return receipt;
    }

    /** 构造安全日志上下文。 */
    private static AgentLogContext logContext(ExecutionIdentity identity) {
        return AgentLogContext.task(identity.threadId(), identity.turnId(), identity.taskId())
                .withStep(identity.stepId())
                .withToolCall(identity.toolCallId());
    }
}
