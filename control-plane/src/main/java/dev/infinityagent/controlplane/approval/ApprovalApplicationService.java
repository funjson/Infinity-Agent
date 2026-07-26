package dev.infinityagent.controlplane.approval;

import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.policy.approval.ApprovalDecision;
import dev.infinityagent.policy.approval.ApprovalDecisionPort;
import dev.infinityagent.policy.approval.ApprovalDecisionResult;
import dev.infinityagent.policy.approval.ApprovalDecisionStatus;
import dev.infinityagent.policy.approval.ApprovalOutcome;
import dev.infinityagent.policy.approval.ApprovalRequest;
import dev.infinityagent.policy.approval.ApprovalRequestPort;
import dev.infinityagent.policy.approval.ApprovalScope;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 提供审批请求查询、原子决定和审批后任务恢复的应用服务。
 */
@Service
public final class ApprovalApplicationService {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(ApprovalApplicationService.class);

    private final ApprovalRequestPort requestPort;
    private final ApprovalDecisionPort decisionPort;
    private final ApprovalTaskResumer taskResumer;
    private final Clock clock;

    /**
     * 创建审批应用服务。
     *
     * @param requestPort 审批请求查询端口
     * @param decisionPort 审批决定原子写入端口
     * @param taskResumer 审批后任务恢复协调器
     * @param clock 统一时钟
     */
    public ApprovalApplicationService(
            ApprovalRequestPort requestPort,
            ApprovalDecisionPort decisionPort,
            ApprovalTaskResumer taskResumer,
            Clock clock
    ) {
        this.requestPort = Objects.requireNonNull(requestPort, "requestPort 不能为空");
        this.decisionPort = Objects.requireNonNull(decisionPort, "decisionPort 不能为空");
        this.taskResumer = Objects.requireNonNull(taskResumer, "taskResumer 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
    }

    /**
     * 查询一个待审批或已决定请求。
     *
     * @param requestId 审批请求标识
     * @return 请求存在时返回完整授权事实
     */
    public Optional<ApprovalRequest> findRequest(UUID requestId) {
        return requestPort.findById(Objects.requireNonNull(requestId, "requestId 不能为空"));
    }

    /**
     * 原子应用审批决定，并在批准或拒绝后触发同一 Task 继续执行。
     *
     * <p>拒绝不是任务终态：Runtime 恢复后会把拒绝转换成模型可见 Tool Result。取消则由
     * MySQL 审批事务直接收口 Task、Turn 和 Thread，不再触发调度。</p>
     *
     * @param requestId 审批请求标识
     * @param expectedTaskAttempt 调用方观察到的任务执行代次
     * @param outcome 批准、拒绝或取消
     * @param scope 审批适用范围
     * @param decidedBy 审批操作者审计标识
     * @return 幂等决定与恢复结果
     */
    public ApprovalActionResult decide(
            UUID requestId,
            int expectedTaskAttempt,
            ApprovalOutcome outcome,
            ApprovalScope scope,
            String decidedBy
    ) {
        Objects.requireNonNull(requestId, "requestId 不能为空");
        if (expectedTaskAttempt < 1) {
            throw new IllegalArgumentException("expectedTaskAttempt 必须大于零");
        }
        if (scope != ApprovalScope.CALL) {
            // 当前授权运行时只会按确定 requestId 恢复同一 Tool Call，尚未实现按审批键
            // 查找 TURN/SESSION 级缓存。这里失败关闭，避免 API 声称已经授予实际不会复用的范围。
            throw new IllegalArgumentException("当前阶段只支持 CALL 审批范围");
        }
        ApprovalDecision decision = new ApprovalDecision(
                requestId,
                Objects.requireNonNull(outcome, "outcome 不能为空"),
                Objects.requireNonNull(scope, "scope 不能为空"),
                decidedBy,
                clock.instant()
        );
        ApprovalDecisionResult stored = decisionPort.decide(decision, expectedTaskAttempt);
        ApprovalRequest request = requestPort.findById(requestId).orElse(null);
        ApprovalResumeDisposition resume = resumeAfterDecision(stored, request);
        logDecision(stored, request, resume);
        return new ApprovalActionResult(stored, request, resume);
    }

    /**
     * 只在决定已生效且任务需要继续运行时触发调度。
     */
    private ApprovalResumeDisposition resumeAfterDecision(
            ApprovalDecisionResult stored,
            ApprovalRequest request
    ) {
        if (request == null || (stored.status() != ApprovalDecisionStatus.APPLIED
                && stored.status() != ApprovalDecisionStatus.ALREADY_APPLIED)) {
            return ApprovalResumeDisposition.NOT_ATTEMPTED;
        }
        ApprovalDecision effective = stored.effectiveDecision();
        if (effective.outcome() == ApprovalOutcome.CANCEL) {
            return ApprovalResumeDisposition.CANCELLED;
        }
        return taskResumer.resume(request.taskId());
    }

    /**
     * 写入不包含操作者、权限资源、摘要或工具参数的安全审批日志。
     */
    private static void logDecision(
            ApprovalDecisionResult result,
            ApprovalRequest request,
            ApprovalResumeDisposition resume
    ) {
        AgentLogContext context = request == null
                ? AgentLogContext.empty()
                : AgentLogContext.task(request.threadId(), request.turnId(), request.taskId())
                .withStep(request.stepId())
                .withToolCall(request.callId());
        String outcome = result.effectiveDecision() == null
                ? "NONE"
                : result.effectiveDecision().outcome().name();
        LOGGER.info(
                "infinity.agent.approval.decided",
                context,
                "status=" + result.status() + " outcome=" + outcome + " resume=" + resume
        );
    }

    /**
     * 汇总持久化决定、原请求和恢复结果供 HTTP 层映射。
     *
     * @param decisionResult 审批决定端口结果
     * @param request 审批请求；请求不存在时为空
     * @param resumeDisposition 任务恢复处理结果
     */
    public record ApprovalActionResult(
            ApprovalDecisionResult decisionResult,
            ApprovalRequest request,
            ApprovalResumeDisposition resumeDisposition
    ) {
        /**
         * 校验应用结果中的必填事实。
         */
        public ApprovalActionResult {
            Objects.requireNonNull(decisionResult, "decisionResult 不能为空");
            Objects.requireNonNull(resumeDisposition, "resumeDisposition 不能为空");
        }
    }
}
