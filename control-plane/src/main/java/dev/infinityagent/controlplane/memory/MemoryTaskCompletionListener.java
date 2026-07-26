package dev.infinityagent.controlplane.memory;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.task.TaskKind;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.memory.spi.MemoryStore;
import dev.infinityagent.runtime.api.RunTurnResult;
import dev.infinityagent.runtime.scheduler.TaskCompletionListener;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/**
 * 在成功根 Task 进入 Thread Idle 后幂等登记长期记忆候选。
 */
public final class MemoryTaskCompletionListener implements TaskCompletionListener {
    private static final InfinityLogger LOGGER =
            InfinityLogger.getLogger(MemoryTaskCompletionListener.class);

    private final MemoryStore store;
    private final Clock clock;

    /** 创建记忆候选监听器。 */
    public MemoryTaskCompletionListener(MemoryStore store, Clock clock) {
        this.store = Objects.requireNonNull(store, "store 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
    }

    /**
     * 只登记正常完成的普通会话任务。
     *
     * <p>当前版本尚未开放 Subagent，因此普通 Task 都是根会话。阶段十以后增加子任务时，
     * 子任务必须携带显式 ephemeral/root 标记，不能靠 TaskKind 猜测。</p>
     */
    @Override
    public void onTaskCompleted(AgentTask task, RunTurnResult result) {
        if (result.taskStatus() != TaskStatus.COMPLETED || task.kind() != TaskKind.REGULAR) {
            return;
        }
        try {
            store.enqueue(
                    UUID.nameUUIDFromBytes(("memory:" + task.id()).getBytes(
                            java.nio.charset.StandardCharsets.UTF_8
                    )),
                    task.threadId(),
                    task.id(),
                    clock.instant()
            );
        } catch (RuntimeException failure) {
            // 记忆是 Task 终态之后的旁路增强。登记失败不能改变已提交的 RunTurnResult。
            LOGGER.warn(
                    "infinity.agent.memory.enqueue_failed",
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    "errorType=" + failure.getClass().getSimpleName()
            );
        }
    }
}
