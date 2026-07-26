package dev.infinityagent.runtime.step;

import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.runtime.exception.ReconciliationRequiredException;
import dev.infinityagent.runtime.support.Hashing;
import java.util.Objects;
import java.util.UUID;

/**
 * 在每次模型采样前捕获不可变的 Turn、世界状态和工具目录快照。
 */
public final class StepContextFactory {
    private final WorldStateProvider worldStateProvider;
    private final ToolCatalogProvider toolCatalogProvider;

    /**
     * 创建步骤快照工厂，并固定世界状态与工具目录的快照来源。
     */
    public StepContextFactory(
            WorldStateProvider worldStateProvider,
            ToolCatalogProvider toolCatalogProvider
    ) {
        this.worldStateProvider = Objects.requireNonNull(
                worldStateProvider,
                "worldStateProvider 不能为空"
        );
        this.toolCatalogProvider = Objects.requireNonNull(
                toolCatalogProvider,
                "toolCatalogProvider 不能为空"
        );
    }

    /**
     * 根据持久化步骤重新捕获当前世界状态和工具目录，并校验快照指纹是否发生漂移。
     */
    public StepContextSnapshot restore(
            TurnContextSnapshot turn,
            AgentStep persisted
    ) {
        Objects.requireNonNull(turn, "turn 不能为空");
        Objects.requireNonNull(persisted, "persisted 不能为空");
        WorldStateSnapshot worldState = worldStateProvider.capture(turn);
        // 延迟工具可能由当前未完成 Step 的 tool_search 激活。恢复原 Step 时必须
        // 排除这批“下一 Step 生效”的定义，否则会把正常的渐进式发现误判为漂移。
        ToolCatalogSnapshot tools = toolCatalogProvider.captureForRestore(
                turn,
                worldState,
                persisted.id()
        );
        if (!persisted.worldStateHash().equals(worldState.hash())
                || !persisted.toolCatalogHash().equals(tools.hash())
                || !persisted.workspaceRevision().equals(worldState.workspaceRevision())) {
            throw new ReconciliationRequiredException(
                    "未完成步骤快照与当前运行时世界状态不一致，需要重新采样或人工对账"
            );
        }
        return new StepContextSnapshot(
                persisted.id(),
                persisted.sequence(),
                persisted.taskAttempt(),
                turn,
                worldState,
                tools,
                persisted.snapshotFingerprint()
        );
    }

    /**
     * 捕获一次模型采样使用的不可变上下文快照。
     */
    public StepContextSnapshot capture(
            TurnContextSnapshot turn,
            int stepNumber,
            int taskAttempt
    ) {
        WorldStateSnapshot worldState = worldStateProvider.capture(turn);
        ToolCatalogSnapshot tools = toolCatalogProvider.capture(turn, worldState);
        UUID stepId = UUID.randomUUID();
        String canonical = turn.configurationFingerprint()
                + "\n" + turn.modelRef().providerId()
                + "\n" + turn.modelRef().modelId()
                + "\n" + stepNumber
                + "\n" + taskAttempt
                + "\n" + worldState.hash()
                + "\n" + tools.hash();
        return new StepContextSnapshot(
                stepId,
                stepNumber,
                taskAttempt,
                turn,
                worldState,
                tools,
                Hashing.sha256(canonical)
        );
    }
}
