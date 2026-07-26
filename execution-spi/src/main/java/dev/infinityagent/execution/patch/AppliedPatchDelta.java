package dev.infinityagent.execution.patch;

import java.util.List;
import java.util.Objects;

/**
 * 表示 Worker 已经确认提交到工作区的精确补丁变化。
 *
 * <p>该类型对应 Codex TurnDiffTracker 接收的精确 AppliedPatchDelta。只有 Worker
 * 完成原内容哈希复核并成功写入后，变化才能出现在此对象中。</p>
 */
public record AppliedPatchDelta(List<PatchFileMutation> changes, boolean exact) {
    /**
     * 复制变化列表并拒绝空的成功补丁。
     */
    public AppliedPatchDelta {
        Objects.requireNonNull(changes, "changes 不能为空");
        changes = List.copyOf(changes);
        if (changes.isEmpty()) {
            throw new IllegalArgumentException("AppliedPatchDelta 至少需要一个变化");
        }
    }
}
