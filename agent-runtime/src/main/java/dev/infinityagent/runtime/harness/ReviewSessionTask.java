package dev.infinityagent.runtime.harness;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.task.TaskKind;

import java.util.Objects;

/**
 * 执行与 Codex ReviewTask 对齐的独立审查工作流。
 *
 * <p>Review 与普通 Turn 复用同一个可靠采样循环，但通过 TaskKind 在 Step Context 捕获
 * 时移除写工具、网络工具和协作工具，因此 Reviewer 不能修改被审查对象或继续派生
 * 子代理。结构化 Finding Schema 尚未进入统一模型 SPI，当前保留 Codex 同语义的
 * 纯文本回退结果。</p>
 */
public final class ReviewSessionTask implements SessionTask {
    private final RegularSessionTask delegate = new RegularSessionTask();

    /**
     * 返回 Review 工作流类型。
     */
    @Override
    public TaskKind kind() {
        return TaskKind.REVIEW;
    }

    /**
     * 在 Review 工具目录约束下复用稳定的模型—工具—观察循环。
     */
    @Override
    public SessionTaskResult run(
            TaskExecutionContext context,
            CancellationSignal cancellationSignal
    ) {
        Objects.requireNonNull(context, "context 不能为空");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        return delegate.run(context, cancellationSignal);
    }
}
