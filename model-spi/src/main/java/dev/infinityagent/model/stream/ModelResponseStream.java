package dev.infinityagent.model.stream;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.model.output.ModelOutput;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.model.request.ModelRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 定义 Runtime 主动拉取类型化模型事件的流边界。
 *
 * <p>pull 语义确保权威的完成项由 Runtime 当前调用栈处理，处理失败会终止 sampling，
 * 不会像 UI 观察器异常那样被安全降级。流自然结束前必须出现一个 sampling 终态事件。</p>
 */
public interface ModelResponseStream extends AutoCloseable {

    /**
     * 拉取下一条模型事件；物理流结束时返回空结果。
     *
     * @param cancellationSignal 当前任务取消信号
     * @return 下一条事件，或表示 EOF 的空结果
     */
    Optional<ModelResponseEvent> next(CancellationSignal cancellationSignal);

    /**
     * 关闭底层供应商连接或释放合成流资源。
     */
    @Override
    void close();

    /**
     * 把同步网关返回的完整步骤转换为与真实流相同的类型化事件序列。
     *
     * @param request 当前模型请求
     * @param step 完整模型步骤
     * @return 仅包含完成项与 sampling 终态的合成流
     */
    static ModelResponseStream fromStep(ModelRequest request, ModelStep step) {
        Objects.requireNonNull(request, "request 不能为空");
        Objects.requireNonNull(step, "step 不能为空");
        ModelStreamContext context = ModelStreamContext.from(request);
        List<ModelResponseEvent> events = new ArrayList<>(step.outputs().size() + 1);
        long sequence = 0;
        for (int outputIndex = 0; outputIndex < step.outputs().size(); outputIndex++) {
            ModelOutput output = step.outputs().get(outputIndex);
            events.add(new ModelOutputItemCompleted(
                    context,
                    sequence++,
                    outputIndex,
                    "synthetic:" + outputIndex,
                    List.of(output)
            ));
        }
        if (step.stopReason() == ModelStopReason.FINAL
                || step.stopReason() == ModelStopReason.TOOL_CALLS) {
            events.add(new ModelResponseCompleted(
                    context,
                    sequence,
                    step.stopReason(),
                    step.usage()
            ));
        } else {
            events.add(new ModelResponseTerminated(
                    context,
                    sequence,
                    step.stopReason(),
                    step.usage(),
                    step.outputs().stream()
                            .filter(output -> !(output instanceof ModelToolCallOutput))
                            .toList()
            ));
        }
        return fromEvents(events);
    }

    /**
     * 创建按给定顺序返回事件的内存流，主要供同步网关适配和确定性测试使用。
     *
     * @param events 完整事件序列
     * @return 内存模型事件流
     */
    static ModelResponseStream fromEvents(List<? extends ModelResponseEvent> events) {
        List<ModelResponseEvent> immutableEvents = List.copyOf(
                Objects.requireNonNull(events, "events 不能为空")
        );
        return new ModelResponseStream() {
            private int index;
            private boolean closed;

            /** 按顺序返回下一条内存事件。 */
            @Override
            public Optional<ModelResponseEvent> next(CancellationSignal cancellationSignal) {
                Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
                cancellationSignal.throwIfCancellationRequested();
                if (closed || index >= immutableEvents.size()) {
                    return Optional.empty();
                }
                return Optional.of(immutableEvents.get(index++));
            }

            /** 标记内存流已经关闭。 */
            @Override
            public void close() {
                closed = true;
            }
        };
    }
}
