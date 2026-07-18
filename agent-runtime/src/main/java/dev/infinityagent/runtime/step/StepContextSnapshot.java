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
        Objects.requireNonNull(stepId, "stepId 不能为空");
        Objects.requireNonNull(turn, "turn 不能为空");
        Objects.requireNonNull(worldState, "worldState 不能为空");
        Objects.requireNonNull(toolCatalog, "toolCatalog 不能为空");
        Objects.requireNonNull(fingerprint, "fingerprint 不能为空");
        if (stepNumber < 1 || taskAttempt < 1) {
            throw new IllegalArgumentException("stepNumber 和 taskAttempt 必须为正数");
        }
    }
}
