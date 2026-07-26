package dev.infinityagent.runtime.tool;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 为单进程测试提供 Thread 级延迟工具激活存储。
 */
public final class InMemoryToolActivationStore implements ToolActivationStore {
    private final Map<UUID, Map<String, UUID>> activated = new ConcurrentHashMap<>();

    /** 返回激活名称的不可变快照。 */
    @Override
    public Set<String> listActivated(UUID threadId) {
        return Set.copyOf(activated.getOrDefault(threadId, Map.of()).keySet());
    }

    /** 返回排除指定来源 Step 后的激活名称快照。 */
    @Override
    public Set<String> listActivatedExcept(UUID threadId, UUID excludedStepId) {
        return activated.getOrDefault(threadId, Map.of()).entrySet().stream()
                .filter(entry -> !entry.getValue().equals(excludedStepId))
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** 幂等合并激活名称，并保留首次产生激活的 Step。 */
    @Override
    public void activate(
            UUID threadId,
            UUID sourceStepId,
            Set<String> toolNames,
            Instant now
    ) {
        activated.compute(threadId, (ignored, existing) -> {
            Map<String, UUID> merged = new LinkedHashMap<>(
                    existing == null ? Map.of() : existing
            );
            for (String toolName : toolNames) {
                // 首次激活来源决定恢复排除语义，重复搜索不能覆盖它。
                merged.putIfAbsent(toolName, sourceStepId);
            }
            return Map.copyOf(merged);
        });
    }
}
