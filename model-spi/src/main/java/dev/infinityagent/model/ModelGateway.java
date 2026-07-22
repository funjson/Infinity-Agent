package dev.infinityagent.model;

import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.stream.ModelResponseStream;
import dev.infinityagent.domain.cancellation.CancellationSignal;

import java.util.Objects;

/**
 * 定义 Runtime 调用任意模型供应商的统一网关边界。
 */
@FunctionalInterface
public interface ModelGateway {

    /**
     * 生成一个原子的模型采样步骤。
     *
     * <p>重试和任务生命周期由 Runtime 统一控制。供应商适配器必须使用
     * {@link ModelException} 对失败分类，并在流式接收期间定期观察取消信号。</p>
     *
     * @param request Provider 无关的模型请求
     * @param cancellationSignal 协作式取消信号
     * @return 标准化模型步骤
     */
    ModelStep generate(ModelRequest request, CancellationSignal cancellationSignal);

    /**
     * 打开由 Runtime 主动拉取的类型化模型事件流。
     *
     * <p>默认实现把同步 {@link #generate(ModelRequest, CancellationSignal)} 结果合成为
     * 完成项和 sampling 终态事件。真实流式网关应覆盖该方法，将供应商的 item done 与
     * response completed 边界映射到内部事件。</p>
     *
     * @param request Provider 无关的模型请求
     * @param cancellationSignal 协作式取消信号
     * @return 可关闭的模型事件流
     */
    default ModelResponseStream openStream(
            ModelRequest request,
            CancellationSignal cancellationSignal
    ) {
        Objects.requireNonNull(request, "request 不能为空");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        ModelStep step = generate(request, cancellationSignal);
        cancellationSignal.throwIfCancellationRequested();
        return ModelResponseStream.fromStep(request, step);
    }
}
