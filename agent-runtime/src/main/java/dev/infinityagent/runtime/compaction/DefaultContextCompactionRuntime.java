package dev.infinityagent.runtime.compaction;

import dev.infinityagent.compaction.service.CompactionContext;
import dev.infinityagent.compaction.service.ContextCompactionService;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.runtime.store.AgentStateStore;

import java.time.Clock;
import java.util.Objects;

/**
 * 把 Agent Runtime 当前可见 Transcript 转换为阶段八压缩服务输入。
 */
public final class DefaultContextCompactionRuntime implements ContextCompactionRuntime {
    private final AgentStateStore stateStore;
    private final ContextCompactionService service;
    private final Clock clock;

    /** 创建默认压缩运行时。 */
    public DefaultContextCompactionRuntime(
            AgentStateStore stateStore,
            ContextCompactionService service,
            Clock clock
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
        this.service = Objects.requireNonNull(service, "service 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
    }

    /** 捕获当前模型可见历史，并在同一个安全点内完成压缩检查。 */
    @Override
    public void compactIfNeeded(
            AgentTask task,
            ModelInfo modelInfo,
            CancellationSignal cancellationSignal
    ) {
        service.compactIfNeeded(
                new CompactionContext(
                        task.threadId(),
                        task.turnId(),
                        task.id(),
                        task.attempt(),
                        task.modelRef(),
                        modelInfo,
                        stateStore.listThreadTranscript(task.threadId()),
                        clock.instant()
                ),
                cancellationSignal
        );
    }
}
