package dev.infinityagent.runtime.step;

import java.util.Objects;
import java.util.UUID;

/**
 * 保存单次模型采样所使用的完整不可变上下文快照。
 */
public record StepContextSnapshot(
        UUID stepId,
        int stepNumber,
        int taskAttempt,
        TurnContextSnapshot turn,
        WorldStateSnapshot worldState,
        ToolCatalogSnapshot toolCatalog,
        String fingerprint
) {
    /**
     * 校验步骤标识、任务尝试次数、轮次快照、世界状态、工具目录和综合指纹。
     */
    public StepContextSnapshot {
        Objects.requireNonNull(stepId, "stepId must not be null");
        Objects.requireNonNull(turn, "turn must not be null");
        Objects.requireNonNull(worldState, "worldState must not be null");
        Objects.requireNonNull(toolCatalog, "toolCatalog must not be null");
        Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        if (stepNumber < 1 || taskAttempt < 1) {
            throw new IllegalArgumentException("stepNumber and taskAttempt must be positive");
        }
    }
}
