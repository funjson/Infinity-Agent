package dev.infinityagent.runtime.tool;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * 持久化 Thread 已通过工具搜索激活的延迟工具。
 */
public interface ToolActivationStore {
    /** 返回指定 Thread 当前激活的工具名称。 */
    Set<String> listActivated(UUID threadId);

    /**
     * 返回指定 Thread 的激活工具，但排除由正在恢复的 Step 首次产生的激活。
     *
     * <p>这使未完成的 {@code tool_search} 可以按照原始工具目录恢复；一旦该 Step
     * 完成，新工具仍会自然出现在下一次采样中。</p>
     */
    Set<String> listActivatedExcept(UUID threadId, UUID excludedStepId);

    /**
     * 幂等激活一组工具，供下一个 Step 公开完整定义。
     *
     * @param threadId 所属 Thread
     * @param sourceStepId 产生激活结果的 Step
     * @param toolNames 需要激活的工具名称
     * @param now 激活时间
     */
    void activate(UUID threadId, UUID sourceStepId, Set<String> toolNames, Instant now);
}
