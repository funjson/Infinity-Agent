package dev.infinityagent.runtime.model;

import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.request.ModelRequest;

import java.util.List;
import java.util.Objects;

/**
 * 在一次模型尝试到达明确协议终态后观察 Token 用量。
 *
 * <p>监听器只接收标识、模型和计数，不接收 Prompt 或输出正文。失败不能改变已经完成
 * 的模型结果，生产实现应通过幂等键记录用量。</p>
 */
@FunctionalInterface
public interface ModelUsageListener {
    /**
     * 观察一次明确模型终态的用量。
     *
     * @param request 当前模型尝试
     * @param usage 供应商返回的用量
     */
    void onUsage(ModelRequest request, ModelUsage usage);

    /**
     * 返回不记录用量的空监听器。
     *
     * @return 空监听器
     */
    static ModelUsageListener noop() {
        return (request, usage) -> {
            // 未启用生产治理时保持 Runtime 不依赖任何计费基础设施。
        };
    }

    /**
     * 按注册顺序组合监听器；单个治理旁路失败不会影响模型采样事实。
     *
     * @param listeners 待组合监听器
     * @return 组合监听器
     */
    static ModelUsageListener compose(List<ModelUsageListener> listeners) {
        List<ModelUsageListener> values = List.copyOf(
                Objects.requireNonNull(listeners, "listeners 不能为空")
        );
        return (request, usage) -> {
            for (ModelUsageListener listener : values) {
                try {
                    listener.onUsage(request, usage);
                } catch (RuntimeException ignored) {
                    // 模型终态已经形成。治理存储应使用自身恢复和告警，不能导致重复付费请求。
                }
            }
        };
    }
}
