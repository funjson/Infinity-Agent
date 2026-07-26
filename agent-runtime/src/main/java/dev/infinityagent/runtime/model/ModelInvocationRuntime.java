package dev.infinityagent.runtime.model;

import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.support.Sleeper;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.output.ModelOutput;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.model.stream.ModelOutputItemCompleted;
import dev.infinityagent.model.stream.ModelResponseCompleted;
import dev.infinityagent.model.stream.ModelResponseEvent;
import dev.infinityagent.model.stream.ModelResponseStream;
import dev.infinityagent.model.stream.ModelResponseTerminated;
import dev.infinityagent.model.stream.ModelStreamEvent;
import dev.infinityagent.model.stream.ModelStreamContext;
import dev.infinityagent.model.stream.ModelStreamObserver;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 封装模型调用重试、退避、事件记录和取消检查。
 */
public final class ModelInvocationRuntime {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(ModelInvocationRuntime.class);

    private final ModelGateway modelGateway;
    private final AgentStateStore stateStore;
    private final Clock clock;
    private final int maxRetries;
    private final Duration initialDelay;
    private final Duration maximumDelay;
    private final Sleeper sleeper;
    private final ModelStreamObserver streamObserver;
    private final ModelUsageListener usageListener;
    private final RuntimeTelemetry telemetry;
    /**
     * 创建模型调用运行时，并校验重试次数、退避区间、状态存储和时钟依赖。
     */
    public ModelInvocationRuntime(
            ModelGateway modelGateway,
            AgentStateStore stateStore,
            Clock clock,
            int maxRetries,
            Duration initialDelay,
            Duration maximumDelay,
            Sleeper sleeper
    ) {
        this(
                modelGateway,
                stateStore,
                clock,
                maxRetries,
                initialDelay,
                maximumDelay,
                sleeper,
                ModelStreamObserver.NONE,
                ModelUsageListener.noop(),
                RuntimeTelemetry.noop()
        );
    }

    /**
     * 创建带模型增量观察器的调用运行时。
     *
     * <p>观察器不改变重试、持久化或完成裁决。每个事件携带 model attempt，外部消费者
     * 必须按尝试隔离显示内容，不能把失败尝试和重试尝试合并。</p>
     *
     * @param modelGateway 供应商无关模型网关
     * @param stateStore 运行时事实存储
     * @param clock 统一时钟
     * @param maxRetries 最大重试次数
     * @param initialDelay 初始重试延迟
     * @param maximumDelay 最大重试延迟
     * @param sleeper 可观察取消的等待实现
     * @param streamObserver 模型增量观察器
     */
    public ModelInvocationRuntime(
            ModelGateway modelGateway,
            AgentStateStore stateStore,
            Clock clock,
            int maxRetries,
            Duration initialDelay,
            Duration maximumDelay,
            Sleeper sleeper,
            ModelStreamObserver streamObserver
    ) {
        this(
                modelGateway,
                stateStore,
                clock,
                maxRetries,
                initialDelay,
                maximumDelay,
                sleeper,
                streamObserver,
                ModelUsageListener.noop(),
                RuntimeTelemetry.noop()
        );
    }

    /**
     * 创建同时支持流观察和安全用量观察的模型调用运行时。
     *
     * @param modelGateway 供应商无关模型网关
     * @param stateStore 运行时事实存储
     * @param clock 统一时钟
     * @param maxRetries 最大重试次数
     * @param initialDelay 初始重试延迟
     * @param maximumDelay 最大重试延迟
     * @param sleeper 可观察取消的等待实现
     * @param streamObserver 模型增量观察器
     * @param usageListener 模型终态用量观察器
     */
    public ModelInvocationRuntime(
            ModelGateway modelGateway,
            AgentStateStore stateStore,
            Clock clock,
            int maxRetries,
            Duration initialDelay,
            Duration maximumDelay,
            Sleeper sleeper,
            ModelStreamObserver streamObserver,
            ModelUsageListener usageListener
    ) {
        this(
                modelGateway,
                stateStore,
                clock,
                maxRetries,
                initialDelay,
                maximumDelay,
                sleeper,
                streamObserver,
                usageListener,
                RuntimeTelemetry.noop()
        );
    }

    /**
     * 创建同时支持流观察、用量记账和遥测的模型调用运行时。
     */
    public ModelInvocationRuntime(
            ModelGateway modelGateway,
            AgentStateStore stateStore,
            Clock clock,
            int maxRetries,
            Duration initialDelay,
            Duration maximumDelay,
            Sleeper sleeper,
            ModelStreamObserver streamObserver,
            ModelUsageListener usageListener,
            RuntimeTelemetry telemetry
    ) {
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway must not be null");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper must not be null");
        this.streamObserver = Objects.requireNonNull(
                streamObserver,
                "streamObserver must not be null"
        );
        this.usageListener = Objects.requireNonNull(usageListener, "usageListener 不能为空");
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry 不能为空");
        if (maxRetries < 0) {
            throw new IllegalArgumentException("maxRetries must be non-negative");
        }
        this.maxRetries = maxRetries;
        this.initialDelay = requirePositive(initialDelay, "initialDelay");
        this.maximumDelay = requirePositive(maximumDelay, "maximumDelay");
    }
    /**
     * 执行一次模型调用，包含取消检查、重试退避和事件记录。
     */
    public ModelStep invoke(ModelRequest baseRequest, CancellationSignal cancellationSignal) {
        Objects.requireNonNull(baseRequest, "baseRequest must not be null");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal must not be null");

        int attempt = 1;
        while (true) {
            cancellationSignal.throwIfCancellationRequested();
            ModelRequest request = baseRequest.withModelAttempt(attempt);
            boolean requestRecorded = stateStore.appendItem(
                    UUID.randomUUID(),
                    request.threadId(),
                    request.turnId(),
                    request.taskId(),
                    request.stepId(),
                    request.taskAttempt(),
                    AgentItemType.MODEL_REQUEST,
                    EventPayloads.modelRequest(
                            request.stepNumber(),
                            attempt,
                            request.messages().size(),
                            request.tools().size(),
                            request.snapshotFingerprint()
                    ),
                    clock.instant()
            ).isPresent();
            if (!requestRecorded) {
                // Task attempt 是执行者所有权的 fencing token。若恢复器已接管该 Step，
                // 旧执行者必须在发起新的供应商请求前停止，避免产生额外费用和晚到输出。
                throw new IllegalStateException(
                        "模型调用失去 task attempt 写入权：" + request.taskId()
                );
            }
            try (RuntimeTelemetry.ModelCallScope scope = telemetry.openModelCall(request)) {
                try {
                    ModelStep step = consumeModelStream(request, cancellationSignal);
                    scope.success(step.usage());
                    return step;
                } catch (RuntimeException failure) {
                    scope.failure(failure);
                    throw failure;
                }
            } catch (ModelException failure) {
                if (!failure.retryable() || attempt > maxRetries) {
                    throw failure;
                }
                Duration delay = failure.retryAfter().isPresent()
                        ? failure.retryAfter().orElseThrow()
                        : backoff(attempt);
                boolean retryRecorded = stateStore.appendItem(
                        UUID.randomUUID(),
                        request.threadId(),
                        request.turnId(),
                        request.taskId(),
                        request.stepId(),
                        request.taskAttempt(),
                        AgentItemType.MODEL_RETRY,
                        EventPayloads.modelRetry(failure.kind().name(), attempt, delay.toMillis()),
                        clock.instant()
                ).isPresent();
                if (!retryRecorded) {
                    // 恢复可能发生在一次失败请求与退避之间。此时不能再休眠并重试旧 Step。
                    throw new IllegalStateException(
                            "模型重试失去 task attempt 写入权：" + request.taskId(),
                            failure
                    );
                }
                LOGGER.warn(
                        "infinity.agent.model.retry",
                        request.threadId(),
                        request.turnId(),
                        request.taskId(),
                        "step=" + request.stepNumber() + " retry=" + attempt
                                + " kind=" + failure.kind().name()
                );
                sleeper.sleep(delay, cancellationSignal);
                attempt++;
            }
        }
    }

    /**
     * 主动拉取并裁决一次类型化模型响应流。
     *
     * <p>瞬时 delta 只交给安全观察器；完整输出项由当前调用栈聚合，不能被观察器异常
     * 吞掉。sampling 只有收到明确的正常或非正常终态才返回 {@link ModelStep}，物理 EOF
     * 不能替代协议终态。</p>
     */
    private ModelStep consumeModelStream(
            ModelRequest request,
            CancellationSignal cancellationSignal
    ) {
        List<ModelOutput> completedOutputs = new ArrayList<>();
        Set<Long> outputIndexes = new HashSet<>();
        Set<String> providerItemIds = new HashSet<>();
        ModelStreamObserver safeStreamObserver = safeObserver(request);
        long lastSequence = -1;

        try (ModelResponseStream stream = modelGateway.openStream(request, cancellationSignal)) {
            while (true) {
                cancellationSignal.throwIfCancellationRequested();
                Optional<ModelResponseEvent> next = stream.next(cancellationSignal);
                if (next.isEmpty()) {
                    throw new ModelException(
                            ModelErrorKind.RETRYABLE_TRANSPORT,
                            "模型流在 sampling 终态前结束"
                    );
                }
                ModelResponseEvent event = next.orElseThrow();
                validateEventEnvelope(request, event, lastSequence);
                lastSequence = event.sequence();

                if (event instanceof ModelStreamEvent observation) {
                    safeStreamObserver.onEvent(observation);
                    continue;
                }
                if (event instanceof ModelOutputItemCompleted completed) {
                    if (!outputIndexes.add(completed.outputIndex())
                            || !providerItemIds.add(completed.providerItemId())) {
                        throw new ModelException(
                                ModelErrorKind.FATAL,
                                "模型流返回重复的完整输出项"
                        );
                    }
                    // 只有 OutputItemCompleted 才能进入权威聚合；Added 和 delta 永不形成工具事实。
                    completedOutputs.addAll(completed.outputs());
                    continue;
                }
                if (event instanceof ModelResponseCompleted completed) {
                    validateNormalTerminal(completedOutputs, completed.stopReason());
                    ModelStep step = new ModelStep(
                            List.copyOf(completedOutputs),
                            completed.stopReason(),
                            completed.usage()
                    );
                    notifyUsage(request, step);
                    return step;
                }
                if (event instanceof ModelResponseTerminated terminated) {
                    // failed/incomplete 已经是供应商终态，不属于可重试传输异常。文本和
                    // Provider State 可以交给 Harness 审计收口，但即使 Function Call
                    // 曾经完整到达，也不能在非正常 sampling 后跨过工具派发边界。
                    ModelStep step = new ModelStep(
                            terminated.retainedOutputs(),
                            terminated.stopReason(),
                            terminated.usage()
                    );
                    notifyUsage(request, step);
                    return step;
                }
                throw new ModelException(
                        ModelErrorKind.FATAL,
                        "Runtime 不支持的模型响应事件：" + event.getClass().getSimpleName()
                );
            }
        }
    }

    /**
     * 在隔离边界内通知用量监听器，避免旁路存储失败触发模型重试。
     */
    private void notifyUsage(ModelRequest request, ModelStep step) {
        try {
            usageListener.onUsage(request, step.usage());
        } catch (RuntimeException failure) {
            LOGGER.warn(
                    "infinity.agent.model.usage_listener_failed",
                    AgentLogContext.task(
                            request.threadId(),
                            request.turnId(),
                            request.taskId()
                    ).withStep(request.stepId()),
                    "errorType=" + failure.getClass().getSimpleName()
            );
        }
    }

    /**
     * 校验事件归属当前模型尝试且序号严格递增。
     */
    private static void validateEventEnvelope(
            ModelRequest request,
            ModelResponseEvent event,
            long lastSequence
    ) {
        if (!event.context().equals(ModelStreamContext.from(request))) {
            throw new ModelException(ModelErrorKind.FATAL, "模型流事件归属与当前请求不一致");
        }
        if (event.sequence() <= lastSequence) {
            throw new ModelException(ModelErrorKind.FATAL, "模型流事件序号没有严格递增");
        }
    }

    /**
     * 校验正常终态与已完成工具项是否一致。
     */
    private static void validateNormalTerminal(
            List<ModelOutput> outputs,
            ModelStopReason stopReason
    ) {
        boolean hasToolCall = outputs.stream().anyMatch(ModelToolCallOutput.class::isInstance);
        if (hasToolCall != (stopReason == ModelStopReason.TOOL_CALLS)) {
            throw new ModelException(
                    ModelErrorKind.FATAL,
                    "模型正常终态与已完成工具调用不一致"
            );
        }
    }

    /**
     * 把外部流观察器包装为不会改变模型采样结果的安全观察边界。
     *
     * <p>流事件只用于展示和可观测性。若 UI、SSE 广播或其他观察者抛出异常，不能把
     * 它误判为供应商传输错误并触发重复付费的模型重试。失败只写入不含增量正文的
     * 结构化日志，完整 {@link ModelStep} 仍按原调用继续组装。</p>
     *
     * @param request 当前模型尝试
     * @return 隔离观察器异常的包装器
     */
    private ModelStreamObserver safeObserver(ModelRequest request) {
        AgentLogContext logContext = AgentLogContext
                .task(request.threadId(), request.turnId(), request.taskId())
                .withStep(request.stepId());
        return event -> {
            try {
                streamObserver.onEvent(event);
            } catch (RuntimeException observerFailure) {
                // 这里只记录事件类型、尝试号和异常类型，禁止记录文本或工具参数增量。
                LOGGER.warn(
                        "infinity.agent.model.stream_observer_failed",
                        logContext,
                        "eventType=" + event.getClass().getSimpleName()
                                + " modelAttempt=" + request.modelAttempt()
                                + " errorType=" + observerFailure.getClass().getSimpleName()
                );
            }
        };
    }

    /**
     * 按照重试次数计算受最大延迟限制的指数退避时长。
     */
    private Duration backoff(int retry) {
        long multiplier = 1L << Math.min(Math.max(retry - 1, 0), 20);
        long millis;
        try {
            millis = Math.multiplyExact(initialDelay.toMillis(), multiplier);
        } catch (ArithmeticException overflow) {
            millis = maximumDelay.toMillis();
        }
        return Duration.ofMillis(Math.min(millis, maximumDelay.toMillis()));
    }

    /**
     * 校验持续时间严格大于零，并返回校验通过的值。
     */
    private static Duration requirePositive(Duration value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return value;
    }
}
