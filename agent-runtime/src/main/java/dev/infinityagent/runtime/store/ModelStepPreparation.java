package dev.infinityagent.runtime.store;

import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 描述模型请求发出前必须原子提交的 Step、世界状态和有序模型历史。
 *
 * <p>该事务边界对应 Codex 在采样前固定 Turn Context/World State 的流程。提交成功后
 * 才能调用模型，恢复器因而不会观察到只有 Step、没有快照或缺少上下文片段的半状态。
 * 首次采样时，列表按 Codex 顺序包含世界状态 CONTEXT 和本轮 USER；后续采样只包含
 * 新增或变化的 CONTEXT。</p>
 */
public record ModelStepPreparation(
        AgentStep step,
        WorldStateSnapshot worldState,
        List<TranscriptWrite> transcripts,
        List<ItemWrite> items,
        Instant preparedAt
) {
    /** 校验模型步骤准备命令的完整性。 */
    public ModelStepPreparation {
        Objects.requireNonNull(step, "step must not be null");
        Objects.requireNonNull(worldState, "worldState must not be null");
        transcripts = List.copyOf(Objects.requireNonNull(
                transcripts, "transcripts must not be null"
        ));
        items = List.copyOf(Objects.requireNonNull(items, "items must not be null"));
        Objects.requireNonNull(preparedAt, "preparedAt must not be null");
        if (!step.worldStateHash().equals(worldState.hash())) {
            throw new IllegalArgumentException("step and worldState hash must match");
        }
    }
}
