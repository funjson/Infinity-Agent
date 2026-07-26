package dev.infinityagent.runtime.exception;

import dev.infinityagent.policy.approval.ApprovalRequest;

import java.util.Objects;

/**
 * 表示工具批次在派发前已经持久化审批请求，当前 Task 必须挂起。
 *
 * <p>该异常不是失败终态。Harness 捕获后返回 {@code WAITING_APPROVAL} 快照，调度器随即
 * 释放执行线程和 Lease；审批决定到达后由控制面重新调度同一个 Task attempt。</p>
 */
public final class ApprovalRequiredException extends RuntimeException {
    private final ApprovalRequest request;

    /** 创建只携带审批领域事实、不包含工具原始参数的挂起信号。 */
    public ApprovalRequiredException(ApprovalRequest request) {
        super("Tool approval is required: " + Objects.requireNonNull(request, "request 不能为空").id());
        this.request = request;
    }

    /** 返回已经持久化的审批请求。 */
    public ApprovalRequest request() {
        return request;
    }
}
