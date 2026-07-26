package dev.infinityagent.execution.model;

import dev.infinityagent.execution.patch.AppliedPatchDelta;

import java.time.Instant;
import java.util.Objects;

/**
 * 保存一次沙箱执行的确定终态和有界输出预览。
 */
public record ExecutionResult(
        String executionId,
        ExecutionStatus status,
        Integer exitCode,
        String stdoutPreview,
        String stderrPreview,
        boolean stdoutTruncated,
        boolean stderrTruncated,
        ExecutionFailureKind failureKind,
        String failureCode,
        AppliedPatchDelta appliedPatchDelta,
        Instant startedAt,
        Instant completedAt
) {
    /**
     * 校验终态、失败元数据和补丁变化的一致性。
     */
    public ExecutionResult {
        executionId = requireText(executionId, "executionId");
        Objects.requireNonNull(status, "status 不能为空");
        if (!status.terminal()) {
            throw new IllegalArgumentException("ExecutionResult 只能保存终态");
        }
        stdoutPreview = stdoutPreview == null ? "" : stdoutPreview;
        stderrPreview = stderrPreview == null ? "" : stderrPreview;
        Objects.requireNonNull(startedAt, "startedAt 不能为空");
        Objects.requireNonNull(completedAt, "completedAt 不能为空");
        if (status == ExecutionStatus.SUCCEEDED) {
            if (failureKind != null || failureCode != null) {
                throw new IllegalArgumentException("成功结果不能包含失败元数据");
            }
        } else {
            Objects.requireNonNull(failureKind, "失败结果必须包含 failureKind");
            failureCode = requireText(failureCode, "failureCode");
        }
    }

    /** 校验文本参数。 */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
