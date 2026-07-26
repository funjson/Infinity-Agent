package dev.infinityagent.execution.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 保存查询时刻 Worker 对一次执行的确定认知。
 */
public record ExecutionStatusSnapshot(
        String executionId,
        ExecutionStatus status,
        Instant observedAt,
        Instant startedAt,
        Instant completedAt
) {
    /**
     * 校验执行标识、状态和时间关系。
     */
    public ExecutionStatusSnapshot {
        executionId = requireText(executionId, "executionId");
        Objects.requireNonNull(status, "status 不能为空");
        Objects.requireNonNull(observedAt, "observedAt 不能为空");
        if (status.terminal() && completedAt == null) {
            throw new IllegalArgumentException("终态必须包含 completedAt");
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
