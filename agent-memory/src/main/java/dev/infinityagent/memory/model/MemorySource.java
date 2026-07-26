package dev.infinityagent.memory.model;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.model.info.ModelInfo;

import java.util.Objects;
import java.util.UUID;

/**
 * 保存从 canonical Rollout 读取并完成安全过滤的阶段一输入。
 */
public record MemorySource(
        UUID threadId,
        UUID taskId,
        long rolloutHead,
        String content,
        String sourceCitation,
        ModelRef modelRef,
        ModelInfo modelInfo
) {
    /** 校验来源、Rollout head、内容和模型快照。 */
    public MemorySource {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(content, "content 不能为空");
        Objects.requireNonNull(sourceCitation, "sourceCitation 不能为空");
        Objects.requireNonNull(modelRef, "modelRef 不能为空");
        Objects.requireNonNull(modelInfo, "modelInfo 不能为空");
        if (rolloutHead < 1 || content.isBlank()) {
            throw new IllegalArgumentException("记忆来源必须包含非空 Rollout");
        }
    }
}
