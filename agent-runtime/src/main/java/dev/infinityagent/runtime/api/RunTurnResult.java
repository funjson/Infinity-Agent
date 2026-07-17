package dev.infinityagent.runtime.api;

import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.turn.TurnStatus;

import java.util.Objects;
import java.util.UUID;

/**
 * 封装一个轮次完成、失败或中断后的稳定结果。
 */
public record RunTurnResult(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        ThreadStatus threadStatus,
        TurnStatus turnStatus,
        TaskStatus taskStatus,
        boolean interrupted,
        String finalText,
        String errorCode
) {
    /**
     * 校验轮次终态结果中的关联标识、聚合状态、中断标记和错误码。
     */
    public RunTurnResult {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(threadStatus, "threadStatus must not be null");
        Objects.requireNonNull(turnStatus, "turnStatus must not be null");
        Objects.requireNonNull(taskStatus, "taskStatus must not be null");
        finalText = finalText == null ? "" : finalText;
        errorCode = errorCode == null ? "" : errorCode;
    }
}
