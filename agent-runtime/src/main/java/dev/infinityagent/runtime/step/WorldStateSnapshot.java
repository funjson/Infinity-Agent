package dev.infinityagent.runtime.step;

import dev.infinityagent.runtime.support.Hashing;
import java.util.Objects;

/**
 * 保存一次采样观察到的工作区和环境指纹。
 */
public record WorldStateSnapshot(
        String workspaceRevision,
        String instructionsHash,
        String environmentHash,
        String modelContext,
        String hash
) {
    /**
     * 校验工作区版本、指令哈希、环境哈希、模型可见上下文和综合哈希。
     */
    public WorldStateSnapshot {
        workspaceRevision = requireText(workspaceRevision, "workspaceRevision");
        instructionsHash = requireText(instructionsHash, "instructionsHash");
        environmentHash = requireText(environmentHash, "environmentHash");
        Objects.requireNonNull(modelContext, "modelContext must not be null");
        hash = requireText(hash, "hash");
    }
    /**
     * 创建新的领域对象并持久化其初始状态。
     */
    public static WorldStateSnapshot create(
            String workspaceRevision,
            String instructionsHash,
            String environmentHash,
            String modelContext
    ) {
        String canonical = workspaceRevision + "\n" + instructionsHash + "\n" + environmentHash
                + "\n" + modelContext;
        return new WorldStateSnapshot(
                workspaceRevision,
                instructionsHash,
                environmentHash,
                modelContext,
                Hashing.sha256(canonical)
        );
    }
    /**
     * 创建内容稳定且可用于测试的世界状态快照。
     */
    public static WorldStateSnapshot stable(String workspaceRevision) {
        return create(workspaceRevision, Hashing.sha256("no-instructions"), Hashing.sha256("local"), "");
    }

    /**
     * 校验文本参数非空且去除首尾空白，校验失败时使用字段名称构造稳定异常。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return normalized;
    }
}
