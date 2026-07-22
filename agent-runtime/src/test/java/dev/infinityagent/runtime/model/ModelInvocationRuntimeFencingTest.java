package dev.infinityagent.runtime.model;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.model.TaskModelSnapshot;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.output.ModelProviderStateOutput;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelTextOutput;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.protocol.ModelProtocol;
import dev.infinityagent.runtime.store.ActiveTaskCreation;
import dev.infinityagent.runtime.store.InMemoryAgentStateStore;
import dev.infinityagent.runtime.store.ItemWrite;
import dev.infinityagent.runtime.store.ModelStepPreparation;
import dev.infinityagent.runtime.store.TranscriptWrite;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.model.stream.ModelOutputItemCompleted;
import dev.infinityagent.model.stream.ModelResponseCompleted;
import dev.infinityagent.model.stream.ModelResponseEvent;
import dev.infinityagent.model.stream.ModelResponseStream;
import dev.infinityagent.model.stream.ModelResponseTerminated;
import dev.infinityagent.model.stream.ModelStreamContext;
import dev.infinityagent.model.stream.ModelTextDelta;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证模型调用的 Task attempt 隔离、类型化流裁决和观察器失败边界。
 */
class ModelInvocationRuntimeFencingTest {
    private static final Instant NOW = Instant.parse("2026-07-18T00:00:00Z");
    private static final ModelRef MODEL = new ModelRef("fake", "deterministic");
    private static final TaskModelSnapshot MODEL_SNAPSHOT = new TaskModelSnapshot(
            MODEL, "FAKE", "测试基础指令", true, false, false, false,
            "default-v1", "default-route-v1"
    );

    /**
     * 验证恢复器在一次失败请求后接管任务时，旧执行者不会继续退避和调用供应商。
     */
    @Test
    void 恢复接管后旧模型重试立即停止() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        Fixture fixture = fixture(store);
        AtomicInteger providerCalls = new AtomicInteger();
        ModelInvocationRuntime runtime = new ModelInvocationRuntime(
                (request, signal) -> {
                    providerCalls.incrementAndGet();
                    store.beginTaskRecovery(
                            fixture.task().id(),
                            fixture.task().attempt(),
                            "recovery-owner",
                            NOW.plusSeconds(1),
                            NOW.plusSeconds(30),
                            recoveryStarted()
                    ).orElseThrow();
                    throw new ModelException(
                            ModelErrorKind.RETRYABLE_TRANSPORT,
                            "controlled provider failure"
                    );
                },
                store,
                Clock.fixed(NOW, ZoneOffset.UTC),
                1,
                Duration.ofMillis(1),
                Duration.ofMillis(1),
                (duration, signal) -> {
                    throw new AssertionError("失去 Task attempt 后不应进入模型重试等待");
                }
        );

        assertThrows(
                IllegalStateException.class,
                () -> runtime.invoke(modelRequest(fixture, 1), CancellationSignal.NONE)
        );
        assertEquals(1, providerCalls.get());
        assertEquals(
                0,
                store.listItems(fixture.task().threadId()).stream()
                        .filter(item -> item.type() == AgentItemType.MODEL_RETRY)
                        .count()
        );
    }

    /**
     * 验证一个已经失去 Task attempt 的执行者在发出远程请求之前就会被拒绝。
     */
    @Test
    void 旧TaskAttempt不能发起新的模型请求() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        Fixture fixture = fixture(store);
        store.beginTaskRecovery(
                fixture.task().id(),
                fixture.task().attempt(),
                "recovery-owner",
                NOW.plusSeconds(1),
                NOW.plusSeconds(30),
                recoveryStarted()
        ).orElseThrow();
        AtomicInteger providerCalls = new AtomicInteger();
        ModelInvocationRuntime runtime = new ModelInvocationRuntime(
                (request, signal) -> {
                    providerCalls.incrementAndGet();
                    return new ModelStep(List.of(), ModelStopReason.FINAL, ModelUsage.unknown());
                },
                store,
                Clock.fixed(NOW, ZoneOffset.UTC),
                0,
                Duration.ofMillis(1),
                Duration.ofMillis(1),
                (duration, signal) -> { }
        );

        assertThrows(
                IllegalStateException.class,
                () -> runtime.invoke(modelRequest(fixture, 1), CancellationSignal.NONE)
        );
        assertEquals(0, providerCalls.get());
    }

    /** 验证 UI 或 SSE 观察器异常不会改变模型事实，也不会触发重复付费重试。 */
    @Test
    void 流观察器失败不改变模型采样结果() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        Fixture fixture = fixture(store);
        AtomicInteger streams = new AtomicInteger();
        ModelGateway gateway = streamGateway(request -> {
            streams.incrementAndGet();
            ModelStreamContext context = ModelStreamContext.from(request);
            return List.of(
                    new ModelTextDelta(context, 0, 0, 0, "完"),
                    new ModelOutputItemCompleted(
                            context, 1, 0, "message-1", List.of(new ModelTextOutput("完成"))
                    ),
                    new ModelResponseCompleted(
                            context, 2, ModelStopReason.FINAL, new ModelUsage(8, 2)
                    )
            );
        });
        ModelInvocationRuntime runtime = runtime(
                gateway,
                store,
                event -> {
                    throw new IllegalStateException("受控观察器失败");
                }
        );

        ModelStep result = runtime.invoke(modelRequest(fixture, 1), CancellationSignal.NONE);

        assertEquals(1, streams.get());
        assertEquals(ModelStopReason.FINAL, result.stopReason());
        assertEquals(List.of(new ModelTextOutput("完成")), result.outputs());
    }

    /** 验证物理 EOF 不能替代协议终态，避免把中断的流误判成完整回答。 */
    @Test
    void 缺少Sampling终态的流按可重试传输失败处理() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        Fixture fixture = fixture(store);
        ModelGateway gateway = streamGateway(request -> List.of(
                new ModelOutputItemCompleted(
                        ModelStreamContext.from(request),
                        0,
                        0,
                        "message-1",
                        List.of(new ModelTextOutput("未确认完成"))
                )
        ));
        ModelInvocationRuntime runtime = runtime(gateway, store, event -> { });

        ModelException failure = assertThrows(
                ModelException.class,
                () -> runtime.invoke(modelRequest(fixture, 1), CancellationSignal.NONE)
        );

        assertEquals(ModelErrorKind.RETRYABLE_TRANSPORT, failure.kind());
    }

    /** 验证非正常终态保留安全输出，但不会把同一响应的工具调用交给 Harness。 */
    @Test
    void 非正常终态丢弃工具调用并保留非工具输出顺序() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        Fixture fixture = fixture(store);
        ModelGateway gateway = streamGateway(request -> {
            ModelStreamContext context = ModelStreamContext.from(request);
            return List.of(
                    new ModelOutputItemCompleted(
                            context, 0, 0, "message-1", List.of(new ModelTextOutput("部分文本"))
                    ),
                    new ModelOutputItemCompleted(
                            context, 1, 1, "call-1", List.of(new ModelToolCallOutput(
                                    "call-1", "read_file", "{\"path\":\"README.md\"}"
                            ))
                    ),
                    new ModelOutputItemCompleted(
                            context, 2, 2, "reasoning-1", List.of(new ModelProviderStateOutput(
                                    "fake", ModelProtocol.FAKE, "reasoning", "{}", true
                            ))
                    ),
                    new ModelResponseTerminated(
                            context,
                            3,
                            ModelStopReason.FAILED,
                            ModelUsage.unknown(),
                            List.of(
                                    new ModelTextOutput("部分文本"),
                                    new ModelProviderStateOutput(
                                            "fake", ModelProtocol.FAKE, "reasoning", "{}", true
                                    )
                            )
                    )
            );
        });
        ModelInvocationRuntime runtime = runtime(gateway, store, event -> { });

        ModelStep result = runtime.invoke(modelRequest(fixture, 1), CancellationSignal.NONE);

        assertEquals(ModelStopReason.FAILED, result.stopReason());
        assertEquals(
                List.of(ModelTextOutput.class, ModelProviderStateOutput.class),
                result.outputs().stream().map(Object::getClass).toList()
        );
    }

    /** 创建使用主动拉取事件流的测试模型网关。 */
    private static ModelGateway streamGateway(
            Function<ModelRequest, List<? extends ModelResponseEvent>> events
    ) {
        return new ModelGateway() {
            /** 本测试只允许 Runtime 使用类型化流入口。 */
            @Override
            public ModelStep generate(ModelRequest request, CancellationSignal cancellationSignal) {
                throw new AssertionError("不应调用同步模型入口");
            }

            /** 返回由测试事件构成的确定性拉取流。 */
            @Override
            public ModelResponseStream openStream(
                    ModelRequest request,
                    CancellationSignal cancellationSignal
            ) {
                return ModelResponseStream.fromEvents(events.apply(request));
            }
        };
    }

    /** 创建不重试的模型调用 Runtime，便于测试单次流的裁决结果。 */
    private static ModelInvocationRuntime runtime(
            ModelGateway gateway,
            InMemoryAgentStateStore store,
            dev.infinityagent.model.stream.ModelStreamObserver observer
    ) {
        return new ModelInvocationRuntime(
                gateway,
                store,
                Clock.fixed(NOW, ZoneOffset.UTC),
                0,
                Duration.ofMillis(1),
                Duration.ofMillis(1),
                (duration, signal) -> { },
                observer
        );
    }

    /** 创建带活动任务和模型运行步骤的持久化测试夹具。 */
    private static Fixture fixture(InMemoryAgentStateStore store) {
        UUID threadId = UUID.randomUUID();
        UUID turnId = UUID.randomUUID();
        AgentTask task = AgentTask.regular(
                UUID.randomUUID(), threadId, turnId, MODEL_SNAPSHOT, 8, 1024, true,
                "configuration", NOW
        ).withStatus(TaskStatus.QUEUED, NOW);
        store.createThread(threadId, MODEL, NOW);
        store.createActiveTask(new ActiveTaskCreation(
                task,
                "test",
                new ItemWrite(UUID.randomUUID(), AgentItemType.USER_MESSAGE, "{}", NOW),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TASK_QUEUED, "{}", NOW),
                NOW
        ));
        if (!store.startTaskAttempt(
                task.id(), task.attempt(), java.util.Set.of(TaskStatus.QUEUED),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TASK_STARTED, "{}", NOW),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TURN_STARTED, "{}", NOW),
                NOW
        )) {
            throw new IllegalStateException("测试任务启动失败");
        }
        AgentStep step = new AgentStep(
                UUID.randomUUID(), task.id(), 1, task.attempt(), StepStatus.MODEL_RUNNING,
                "snapshot", "tools", "world", "revision-1", NOW, NOW
        );
        WorldStateSnapshot worldState = WorldStateSnapshot.create(
                "revision-1",
                List.of(WorldStateSectionSnapshot.create("workspace", "revision-1", "test"))
        );
        step = new AgentStep(
                step.id(), step.taskId(), step.sequence(), step.taskAttempt(), step.status(),
                step.snapshotFingerprint(), step.toolCatalogHash(), worldState.hash(),
                step.workspaceRevision(), step.createdAt(), step.updatedAt()
        );
        if (!store.prepareModelStep(
                threadId, turnId, task.id(), task.attempt(),
                new ModelStepPreparation(step, worldState, List.of(), List.of(), NOW)
        )) {
            throw new IllegalStateException("测试步骤准备失败");
        }
        return new Fixture(task, step);
    }

    /** 创建显式区分 Task attempt 与模型重试 attempt 的模型请求。 */
    private static ModelRequest modelRequest(Fixture fixture, int taskAttempt) {
        ModelInfo modelInfo = new ModelInfo(
                fixture.task().modelRef(),
                ModelProtocol.FAKE,
                ModelCapabilities.compatibleDefault(),
                "测试基础指令",
                "default-v1",
                "default-route-v1"
        );
        return new ModelRequest(
                fixture.task().threadId(),
                fixture.task().turnId(),
                fixture.task().id(),
                fixture.step().id(),
                fixture.step().sequence(),
                taskAttempt,
                1,
                fixture.step().snapshotFingerprint(),
                fixture.task().modelRef(),
                modelInfo,
                modelInfo.baseInstructions(),
                List.of(),
                List.of(),
                fixture.task().maxOutputTokens()
        );
    }

    /** 创建与恢复认领同事务追加的生命周期事件。 */
    private static ItemWrite recoveryStarted() {
        return new ItemWrite(
                UUID.randomUUID(), AgentItemType.RECOVERY_STARTED, "{}", NOW.plusSeconds(1)
        );
    }

    /** 保存测试使用的任务和步骤。 */
    private record Fixture(AgentTask task, AgentStep step) { }
}
