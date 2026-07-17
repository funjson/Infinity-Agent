package dev.infinityagent.model.fake.gateway;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.output.ModelStep;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * 按照测试脚本返回模型步骤、异常或阻塞行为。
 */
public final class ScriptedModelGateway implements ModelGateway {
    private final Queue<Action> actions = new ConcurrentLinkedQueue<>();
    private final List<ModelRequest> requests = java.util.Collections.synchronizedList(
            new ArrayList<>()
    );
    /**
     * 向脚本模型追加一个固定采样结果。
     */
    public ScriptedModelGateway enqueueStep(ModelStep step) {
        actions.add((request, cancellationSignal) -> step);
        return this;
    }
    /**
     * 向脚本模型追加一个标准化异常。
     */
    public ScriptedModelGateway enqueueFailure(ModelException exception) {
        actions.add((request, cancellationSignal) -> {
            throw exception;
        });
        return this;
    }
    /**
     * 向脚本模型追加自定义动作。
     */
    public ScriptedModelGateway enqueue(Function<ModelRequest, ModelStep> action) {
        Objects.requireNonNull(action, "action must not be null");
        actions.add((request, cancellationSignal) -> action.apply(request));
        return this;
    }
    /**
     * 向脚本模型追加可由测试控制释放的阻塞动作。
     */
    public ScriptedModelGateway enqueueBlocking(
            CountDownLatch entered,
            CountDownLatch release,
            ModelStep result
    ) {
        Objects.requireNonNull(entered, "entered must not be null");
        Objects.requireNonNull(release, "release must not be null");
        Objects.requireNonNull(result, "result must not be null");
        actions.add((request, cancellationSignal) -> {
            entered.countDown();
            while (true) {
                cancellationSignal.throwIfCancellationRequested();
                try {
                    if (release.await(25, TimeUnit.MILLISECONDS)) {
                        return result;
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    cancellationSignal.throwIfCancellationRequested();
                    throw new IllegalStateException("scripted model wait interrupted", exception);
                }
            }
        });
        return this;
    }
    /**
     * 返回测试期间捕获的模型请求快照。
     */
    public List<ModelRequest> requests() {
        synchronized (requests) {
            return List.copyOf(requests);
        }
    }
    /**
     * 返回脚本模型尚未消费的动作数量。
     */
    public int remainingActions() {
        return actions.size();
    }
    /**
     * 调用模型实现并返回一次标准化采样结果。
     */
    @Override
    public ModelStep generate(ModelRequest request, CancellationSignal cancellationSignal) {
        requests.add(request);
        cancellationSignal.throwIfCancellationRequested();
        Action action = actions.poll();
        if (action == null) {
            throw new IllegalStateException("No scripted model action remains for step " + request.stepNumber());
        }
        return action.run(request, cancellationSignal);
    }

    /**
     * 定义脚本化模型网关的一次可执行动作。
     *
     * <p>每个动作只消费一次，用于让测试精确控制模型在某个步骤返回文本、工具调用或异常。</p>
     */
    @FunctionalInterface
    private interface Action {
        /**
         * 执行脚本化模型动作，并返回当前测试步骤定义的模型结果。
         */
        ModelStep run(ModelRequest request, CancellationSignal cancellationSignal);
    }
}
