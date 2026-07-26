package dev.infinityagent.runtime.goal;

import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.runtime.step.StepContextSnapshot;

import java.time.Duration;

/**
 * 接收一次模型采样对活动 Goal 产生的 Token 与运行时间增量。
 *
 * <p>Runtime 只定义采样时机，不依赖具体 Goal 存储。控制面适配器必须使用 Step 中
 * 已持久化的 Goal 身份栅栏记账，不能在模型返回后把使用量记到后来替换的新 Goal。</p>
 */
@FunctionalInterface
public interface GoalUsageTracker {

    /**
     * 记录一次完整模型采样的使用量。
     *
     * @param step 发起采样时固定的 Step 快照
     * @param usage 供应商返回的 Token 使用量
     * @param elapsed 本次模型采样持续时间
     */
    void record(StepContextSnapshot step, ModelUsage usage, Duration elapsed);

    /**
     * 返回未启用 Goal 能力时使用的空实现。
     *
     * @return 不产生副作用的使用量记录器
     */
    static GoalUsageTracker noop() {
        return (step, usage, elapsed) -> {
            // Goal 扩展未启用时，采样仍保持原有 Runtime 语义。
        };
    }
}
