package dev.infinityagent.controlplane.api;

import dev.infinityagent.controlplane.approval.ApprovalApplicationService;
import dev.infinityagent.controlplane.approval.ApprovalResumeDisposition;
import dev.infinityagent.policy.approval.ApprovalDecisionStatus;
import dev.infinityagent.policy.approval.ApprovalOutcome;
import dev.infinityagent.policy.approval.ApprovalRequest;
import dev.infinityagent.policy.approval.ApprovalScope;
import dev.infinityagent.policy.authorization.PermissionKind;
import dev.infinityagent.policy.authorization.RequestedPermission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 提供待审批工具调用查询和人工决定 HTTP 接口。
 *
 * <p>接口只展示已经由工具参数解析器生成的权限事实，不返回原始工具参数、补丁正文或命令
 * 标准输入。生产部署必须把该管理接口置于认证与授权边界之后；{@code decidedBy} 仅作为
 * 已认证上游传入的审计标识，不能替代身份认证。</p>
 */
@RestController
@RequestMapping("/api/v1/approvals")
public final class ApprovalController {
    private final ApprovalApplicationService approvalService;

    /**
     * 创建审批 HTTP 控制器。
     *
     * @param approvalService 审批应用服务
     */
    public ApprovalController(ApprovalApplicationService approvalService) {
        this.approvalService = approvalService;
    }

    /**
     * 查询审批请求及其精确权限摘要。
     *
     * @param requestId 审批请求标识
     * @return 存在时返回 200，否则返回 404
     */
    @GetMapping("/{requestId}")
    public ResponseEntity<ApprovalResponse> getApproval(@PathVariable UUID requestId) {
        return approvalService.findRequest(requestId)
                .map(ApprovalResponse::from)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * 原子提交审批决定并触发同一任务继续执行。
     *
     * @param requestId 审批请求标识
     * @param request 决定、范围、任务代次和审计操作者
     * @return 决定状态与恢复调度状态
     */
    @PostMapping("/{requestId}/decision")
    public ResponseEntity<ApprovalDecisionResponse> decide(
            @PathVariable UUID requestId,
            @Valid @RequestBody ApprovalDecisionRequest request
    ) {
        var result = approvalService.decide(
                requestId,
                request.expectedTaskAttempt(),
                request.outcome(),
                request.scope(),
                request.decidedBy()
        );
        ApprovalDecisionStatus status = result.decisionResult().status();
        HttpStatus httpStatus = switch (status) {
            case APPLIED, ALREADY_APPLIED -> HttpStatus.OK;
            case REQUEST_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT, STALE_ATTEMPT -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(httpStatus).body(ApprovalDecisionResponse.from(requestId, result));
    }

    /**
     * 描述人工审批决定输入。
     *
     * @param expectedTaskAttempt 审批页面读取请求时观察到的任务代次
     * @param outcome 批准、拒绝或取消
     * @param scope 授权范围；当前阶段只接受 CALL
     * @param decidedBy 已认证上游提供的操作者审计标识
     */
    public record ApprovalDecisionRequest(
            @Min(1) int expectedTaskAttempt,
            @NotNull ApprovalOutcome outcome,
            @NotNull ApprovalScope scope,
            @NotBlank @Size(max = 200) String decidedBy
    ) {
    }

    /**
     * 描述可安全展示给审批人的请求元数据和精确权限。
     *
     * @param id 审批请求标识
     * @param threadId 会话标识
     * @param turnId 轮次标识
     * @param taskId 任务标识
     * @param taskAttempt 任务执行代次
     * @param stepId 步骤标识
     * @param callId 工具调用标识
     * @param toolName 工具名称
     * @param summary 用户可见审批摘要
     * @param suggestedScope 建议授权范围
     * @param permissions 精确权限列表
     * @param createdAt 请求创建时间
     */
    public record ApprovalResponse(
            UUID id,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            int taskAttempt,
            UUID stepId,
            String callId,
            String toolName,
            String summary,
            ApprovalScope suggestedScope,
            List<PermissionResponse> permissions,
            Instant createdAt
    ) {
        /**
         * 把审批领域事实转换为不含原始参数和 Secret 的 HTTP 响应。
         */
        private static ApprovalResponse from(ApprovalRequest request) {
            return new ApprovalResponse(
                    request.id(),
                    request.threadId(),
                    request.turnId(),
                    request.taskId(),
                    request.taskAttempt(),
                    request.stepId(),
                    request.callId(),
                    request.toolName(),
                    request.requirement().userVisibleSummary(),
                    request.requirement().suggestedScope(),
                    request.requirement().permissions().stream()
                            .map(PermissionResponse::from)
                            .toList(),
                    request.createdAt()
            );
        }
    }

    /**
     * 描述审批页面可展示的一项工具权限。
     *
     * @param kind 权限类别
     * @param action 权限动作
     * @param resource 受影响的工作区路径、程序或外部资源标识
     */
    public record PermissionResponse(
            PermissionKind kind,
            String action,
            String resource
    ) {
        /**
         * 从动态权限事实创建 HTTP 响应。
         */
        private static PermissionResponse from(RequestedPermission permission) {
            return new PermissionResponse(
                    permission.kind(),
                    permission.action(),
                    permission.resource()
            );
        }
    }

    /**
     * 描述审批决定的幂等写入结果和任务恢复状态。
     *
     * @param requestId 审批请求标识
     * @param taskId 请求绑定的任务标识；请求不存在时为空
     * @param decisionStatus 决定端口幂等状态
     * @param effectiveOutcome 最终生效决定；未命中或旧代次时为空
     * @param resumeDisposition 恢复调度结果
     */
    public record ApprovalDecisionResponse(
            UUID requestId,
            UUID taskId,
            ApprovalDecisionStatus decisionStatus,
            ApprovalOutcome effectiveOutcome,
            ApprovalResumeDisposition resumeDisposition
    ) {
        /**
         * 从应用服务结果创建 HTTP 响应。
         */
        private static ApprovalDecisionResponse from(
                UUID requestId,
                ApprovalApplicationService.ApprovalActionResult result
        ) {
            var effective = result.decisionResult().effectiveDecision();
            return new ApprovalDecisionResponse(
                    requestId,
                    result.request() == null ? null : result.request().taskId(),
                    result.decisionResult().status(),
                    effective == null ? null : effective.outcome(),
                    result.resumeDisposition()
            );
        }
    }
}
