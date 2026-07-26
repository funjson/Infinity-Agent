package dev.infinityagent.runtime.compaction;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.model.info.ModelInfo;

/**
 * 定义普通 SessionTask 在采样安全点触发上下文压缩的运行时扩展。
 */
@FunctionalInterface
public interface ContextCompactionRuntime {
    /**
     * 在模型采样前检查预算并按需安装 Replacement History。
     *
     * @param task 当前 Task 稳定快照
     * @param modelInfo Turn 冻结的模型信息
     * @param cancellationSignal 协作式取消信号
     */
    void compactIfNeeded(
            AgentTask task,
            ModelInfo modelInfo,
            CancellationSignal cancellationSignal
    );

    /** 返回未启用阶段八能力时使用的空实现。 */
    static ContextCompactionRuntime noop() {
        return (task, modelInfo, cancellationSignal) -> {
            // 测试或最小部署未启用压缩时保持既有采样语义。
        };
    }
}
