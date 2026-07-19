package dev.infinityagent.runtime.model;

import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.support.Sleeper;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.output.ModelStep;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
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
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway must not be null");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper must not be null");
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
            try {
                return modelGateway.generate(request, cancellationSignal);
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
