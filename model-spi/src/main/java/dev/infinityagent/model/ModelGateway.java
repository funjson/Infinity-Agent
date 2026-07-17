package dev.infinityagent.model;

import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.domain.cancellation.CancellationSignal;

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
}
