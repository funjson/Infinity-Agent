package dev.infinityagent.controlplane.goal;

import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.goal.tool.GoalRevisionFenceResolver;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.tool.execution.ToolContext;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 从 Step 持久化的 Goal 世界状态分区恢复采样时修订栅栏。
 */
public final class WorldStateGoalRevisionFenceResolver implements GoalRevisionFenceResolver {
    private final AgentStateStore stateStore;

    /**
     * 创建基于 Step 世界状态的 Goal fence 解析器。
     *
     * @param stateStore 可恢复 Step 世界状态的运行时存储
     */
    public WorldStateGoalRevisionFenceResolver(AgentStateStore stateStore) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
    }

    /**
     * 解析当前工具所属 Step 在模型采样时看到的 goalId 与 revision。
     */
    @Override
    public Optional<GoalRevisionFence> resolve(ToolContext context) {
        Objects.requireNonNull(context, "context 不能为空");
        return stateStore.findWorldStateSnapshot(context.stepId())
                .map(snapshot -> snapshot.section(GoalWorldStateProvider.SECTION_ID))
                .filter(Objects::nonNull)
                .map(WorldStateSectionSnapshot::comparisonState)
                .map(WorldStateGoalRevisionFenceResolver::parse);
    }

    /** 严格解析内部生成的逐行键值，不接受缺失或重复字段。 */
    static GoalRevisionFence parse(String comparisonState) {
        Map<String, String> values = new HashMap<>();
        for (String line : comparisonState.split("\\R")) {
            int separator = line.indexOf('=');
            if (separator < 1 || values.put(line.substring(0, separator), line.substring(separator + 1)) != null) {
                throw new IllegalStateException("Goal 世界状态 fence 格式损坏");
            }
        }
        try {
            return new GoalRevisionFence(
                    UUID.fromString(require(values, "goalId")),
                    Long.parseLong(require(values, "revision"))
            );
        } catch (IllegalArgumentException invalidFence) {
            throw new IllegalStateException("Goal 世界状态 fence 无法解析", invalidFence);
        }
    }

    /** 读取必填 fence 字段。 */
    private static String require(Map<String, String> values, String name) {
        String value = values.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Goal 世界状态缺少 " + name);
        }
        return value;
    }
}
