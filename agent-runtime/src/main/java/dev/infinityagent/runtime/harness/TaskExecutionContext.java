package dev.infinityagent.runtime.harness;

import dev.infinityagent.runtime.model.ModelInvocationRuntime;
import dev.infinityagent.runtime.compaction.ContextCompactionRuntime;
import dev.infinityagent.runtime.goal.GoalUsageTracker;
import dev.infinityagent.runtime.model.TurnModelSnapshotResolver;
import dev.infinityagent.runtime.step.StepContextFactory;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.tool.ToolCallRuntime;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/**
 * 聚合 SessionTask 执行期间需要的状态存储、模型、工具和时钟依赖。
 */
public record TaskExecutionContext(
        UUID taskId,
        AgentStateStore stateStore,
        StepContextFactory stepContextFactory,
        TurnModelSnapshotResolver modelSnapshotResolver,
        ModelInvocationRuntime modelRuntime,
        ToolCallRuntime toolRuntime,
        GoalUsageTracker goalUsageTracker,
        ContextCompactionRuntime compactionRuntime,
        Clock clock
) {
    /**
     * 校验任务工作流执行所需的状态存储、步骤工厂、模型、工具和时钟依赖。
     */
    public TaskExecutionContext {
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(stateStore, "stateStore must not be null");
        Objects.requireNonNull(stepContextFactory, "stepContextFactory must not be null");
        Objects.requireNonNull(modelSnapshotResolver, "modelSnapshotResolver must not be null");
        Objects.requireNonNull(modelRuntime, "modelRuntime must not be null");
        Objects.requireNonNull(toolRuntime, "toolRuntime must not be null");
        Objects.requireNonNull(goalUsageTracker, "goalUsageTracker must not be null");
        Objects.requireNonNull(compactionRuntime, "compactionRuntime must not be null");
        Objects.requireNonNull(clock, "clock must not be null");
    }
}
