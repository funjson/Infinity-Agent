package dev.infinityagent.runtime.store;

import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.turn.TurnStatus;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 描述 Task、Turn、Thread 与终态历史的单事务收口命令。
 *
 * <p>{@code expectedTaskAttempt} 是恢复 attempt 兼任的 fencing token。旧 Lease Owner
 * 即使晚到，也不能用过期 attempt 覆盖新执行器已经接管的聚合状态。</p>
 */
public record TaskFinalization(
        UUID taskId,
        int expectedTaskAttempt,
        Set<TaskStatus> expectedTaskStatuses,
        TaskStatus taskStatus,
        TurnStatus turnStatus,
        ThreadStatus threadStatus,
        TranscriptWrite terminalTranscript,
        ItemWrite terminalItem,
        boolean requireNoPendingInput,
        Instant finalizedAt
) {
    /** 校验终结命令的状态集合、fencing token 和终态内容。 */
    public TaskFinalization {
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(expectedTaskStatuses, "expectedTaskStatuses must not be null");
        expectedTaskStatuses = Set.copyOf(expectedTaskStatuses);
        Objects.requireNonNull(taskStatus, "taskStatus must not be null");
        Objects.requireNonNull(turnStatus, "turnStatus must not be null");
        Objects.requireNonNull(threadStatus, "threadStatus must not be null");
        Objects.requireNonNull(terminalItem, "terminalItem must not be null");
        Objects.requireNonNull(finalizedAt, "finalizedAt must not be null");
        if (expectedTaskAttempt < 1) {
            throw new IllegalArgumentException("expectedTaskAttempt must be positive");
        }
        if (expectedTaskStatuses.isEmpty()) {
            throw new IllegalArgumentException("expectedTaskStatuses must not be empty");
        }
        if (!taskStatus.isTerminal() || !turnStatus.isTerminal()) {
            throw new IllegalArgumentException("taskStatus and turnStatus must be terminal");
        }
    }
}
