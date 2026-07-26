package dev.infinityagent.memory.tool;

import java.util.Objects;
import java.util.UUID;

/**
 * 保存 read_memory 的严格参数。
 *
 * @param memoryId 记忆标识
 */
public record ReadMemoryArguments(UUID memoryId) {
    /** 校验记忆标识。 */
    public ReadMemoryArguments {
        Objects.requireNonNull(memoryId, "memoryId 不能为空");
    }
}
