package dev.infinityagent.runtime.api;


import dev.infinityagent.runtime.config.AgentHarnessConfig;
import dev.infinityagent.runtime.exception.AgentThreadNotFoundException;
import dev.infinityagent.runtime.harness.AgentHarness;
import dev.infinityagent.runtime.harness.RegularSessionTask;
import dev.infinityagent.runtime.model.ModelInvocationRuntime;
import dev.infinityagent.runtime.scheduler.AgentTaskScheduler;
import dev.infinityagent.runtime.step.StepContextFactory;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.runtime.step.WorldStateProvider;
import dev.infinityagent.runtime.store.ModelOutputBatch;
import dev.infinityagent.runtime.store.ModelStepPreparation;
import dev.infinityagent.runtime.store.InMemoryAgentStateStore;
import dev.infinityagent.runtime.store.TranscriptWrite;
import dev.infinityagent.runtime.support.Sleeper;
import dev.infinityagent.runtime.tool.ToolCallRuntime;
import dev.infinityagent.runtime.tool.ToolAuthorizationRuntime;
import dev.infinityagent.runtime.tool.ToolRegistry;
import dev.infinityagent.runtime.submission.SubmissionDisposition;
import dev.infinityagent.runtime.submission.SessionSubmissionLoop;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.message.ModelMessage;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelTextOutput;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.message.ToolResultMessage;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.info.ModelInfoCatalog;
import dev.infinityagent.model.info.StaticModelInfoCatalog;
import dev.infinityagent.model.protocol.ModelProtocol;
import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.execution.ToolResult;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentRuntimeTest {

    /**
     * 缺失 Thread 必须由 Runtime 命令边界返回稳定异常，且不能创建 Submission Loop。
     */
    @Test
    void missingThreadIsRejectedAtRuntimeBoundary() {
        try (Fixture fixture = new Fixture(
                (request, cancellation) -> finalStep("unused"), List.of(), 4
        )) {
            UUID missingThreadId = UUID.randomUUID();

            AgentThreadNotFoundException failure = assertThrows(
                    AgentThreadNotFoundException.class,
                    () -> fixture.runtime.submitTurn(
                            new RunTurnCommand(missingThreadId, "missing thread")
                    )
            );

            assertEquals(missingThreadId, failure.threadId());
            assertTrue(fixture.store.findActiveTaskForThread(missingThreadId).isEmpty());
        }
    }

    /**
     * 验证只有显式 Active Turn 冲突可以转换为 Steer，普通持久化异常必须原样失败。
     */
    @Test
    void ordinaryPersistenceFailureIsNotMisclassifiedAsSteer() {
        IllegalStateException databaseFailure = new IllegalStateException("database unavailable");
        UUID threadId = UUID.randomUUID();
        try (Fixture fixture = new Fixture(
                    (request, cancellation) -> finalStep("unused"), List.of(), 4
                );
                SessionSubmissionLoop loop = new SessionSubmissionLoop(
                    threadId,
                    fixture.store,
                    fixture.scheduler,
                    command -> {
                        throw databaseFailure;
                    },
                    fixture.clock,
                    4
                )) {
            IllegalStateException observed = assertThrows(
                    IllegalStateException.class,
                    () -> loop.submit(new RunTurnCommand(threadId, "must fail"))
            );
            assertEquals(databaseFailure, observed);
        }
    }

    @Test
    void executesToolLoopAndCompletesTheTurn() {
        ModelGateway model = (request, cancellation) -> {
            ToolResultMessage result = request.messages().stream()
                    .filter(ToolResultMessage.class::isInstance)
                    .map(ToolResultMessage.class::cast)
                    .reduce((left, right) -> right)
                    .orElse(null);
            if (result != null) {
                return finalStep("done:" + result.output());
            }
            return toolStep(new ModelToolCallOutput("call-1", "echo", "{\"text\":\"hello\"}"));
        };

        try (Fixture fixture = new Fixture(model, List.of(new EchoTool()), 4)) {
            UUID threadId = fixture.createThread();
            RunTurnResult result = fixture.runtime.runTurn(new RunTurnCommand(threadId, "hello"));

            assertEquals(ThreadStatus.IDLE, result.threadStatus());
            assertEquals(TaskStatus.COMPLETED, result.taskStatus());
            assertEquals("done:hello", result.finalText());
            List<AgentItemType> itemTypes = fixture.store.listItems(threadId).stream()
                    .map(item -> item.type())
                    .toList();
            assertEquals(1, itemTypes.stream()
                    .filter(AgentItemType.TOOL_RESULT::equals)
                    .count());
        }
    }

    @Test
    void unsupportedToolIsReturnedToTheModelInsteadOfCrashingTheHarness() {
        ModelGateway model = (request, cancellation) -> {
            ToolResultMessage result = request.messages().stream()
                    .filter(ToolResultMessage.class::isInstance)
                    .map(ToolResultMessage.class::cast)
                    .reduce((left, right) -> right)
                    .orElse(null);
            if (result != null) {
                assertFalse(result.success());
                return finalStep("recovered");
            }
            return toolStep(new ModelToolCallOutput("call-1", "missing", "{}"));
        };

        try (Fixture fixture = new Fixture(model, List.of(), 4)) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "missing tool")
            );
            assertEquals(TaskStatus.COMPLETED, result.taskStatus());
            assertEquals("recovered", result.finalText());
        }
    }

    @Test
    void stopsAtThePersistedMaximumStepLimit() {
        ModelGateway model = (request, cancellation) -> toolStep(
                new ModelToolCallOutput(
                        "call-" + request.stepNumber(),
                        "echo",
                        "{\"text\":\"again\"}"
                )
        );

        try (Fixture fixture = new Fixture(model, List.of(new EchoTool()), 2)) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "loop")
            );
            assertEquals(TaskStatus.FAILED, result.taskStatus());
            assertEquals("MAX_STEPS_EXCEEDED", result.errorCode());
        }
    }

    @Test
    void recordsInitialContextBeforePreservingTheFreshUserInput() {
        AtomicReference<List<ModelMessage>> observed = new AtomicReference<>();
        ModelGateway model = (request, cancellation) -> {
            observed.set(request.messages());
            return finalStep("done");
        };
        WorldStateSnapshot snapshot = WorldStateSnapshot.create(
                "revision-1",
                List.of(WorldStateSectionSnapshot.create(
                        "project-instructions",
                        "v1",
                        "项目上下文"
                ))
        );
        String originalInput = "\n  保留缩进  \n";

        try (Fixture fixture = new Fixture(
                model, List.of(), 4, ignored -> snapshot
        )) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), originalInput)
            );

            assertEquals(TaskStatus.COMPLETED, result.taskStatus());
            assertEquals(2, observed.get().size());
            assertTrue(messageContent(observed.get().get(0)).contains("项目上下文"));
            assertEquals(originalInput, messageContent(observed.get().get(1)));
        }
    }

    /**
     * 验证 Task 创建阶段不预捕获世界状态，首个真实采样 Step 只捕获并持久化一次。
     *
     * <p>该场景防止恢复到已经删除的任务级 {@code initialWorkspaceRevision} 语义：
     * 模型实际使用的修订必须来自模型采样前建立的 Step 快照。</p>
     */
    @Test
    void capturesWorldStateOnlyForTheActualSamplingStep() {
        AtomicInteger captures = new AtomicInteger();
        WorldStateProvider countingProvider = ignored -> WorldStateSnapshot.stable(
                "revision-" + captures.incrementAndGet()
        );

        try (Fixture fixture = new Fixture(
                (request, cancellation) -> finalStep("done"),
                List.of(),
                4,
                countingProvider
        )) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "inspect")
            );

            assertEquals(TaskStatus.COMPLETED, result.taskStatus());
            assertEquals(1, captures.get());
            AgentStep step = fixture.store.listSteps(result.taskId()).getFirst();
            assertEquals("revision-1", step.workspaceRevision());
            assertEquals(
                    "revision-1",
                    fixture.store.findWorldStateSnapshot(step.id()).orElseThrow()
                            .workspaceRevision()
            );
        }
    }

    @Test
    void defersPendingSteerUntilFreshInputHasBeenSampled() throws Exception {
        CountDownLatch firstSamplingStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstSampling = new CountDownLatch(1);
        AtomicInteger invocation = new AtomicInteger();
        List<List<ModelMessage>> observed = new CopyOnWriteArrayList<>();
        ModelGateway model = (request, cancellation) -> {
            observed.add(List.copyOf(request.messages()));
            if (invocation.getAndIncrement() == 0) {
                firstSamplingStarted.countDown();
                try {
                    assertTrue(releaseFirstSampling.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("测试等待首轮采样被中断", interrupted);
                }
                return toolStep(new ModelToolCallOutput(
                        "call-1", "echo", "{\"text\":\"observed\"}"
                ));
            }
            return finalStep("done");
        };

        try (Fixture fixture = new Fixture(model, List.of(new EchoTool()), 4)) {
            UUID threadId = fixture.createThread();
            var started = fixture.runtime.submitTurn(new RunTurnCommand(threadId, "fresh"));
            assertTrue(firstSamplingStarted.await(5, TimeUnit.SECONDS));

            var steered = fixture.runtime.submitTurn(new RunTurnCommand(threadId, "steer"));
            assertEquals(SubmissionDisposition.STEERED, steered.disposition());
            releaseFirstSampling.countDown();
            RunTurnResult result = started.taskHandle().completion().get(5, TimeUnit.SECONDS);

            assertEquals(TaskStatus.COMPLETED, result.taskStatus());
            assertEquals(List.of("fresh"), userMessageContents(observed.get(0)));
            assertEquals(List.of("fresh", "steer"), userMessageContents(observed.get(1)));
        } finally {
            releaseFirstSampling.countDown();
        }
    }

    @Test
    void lateSteerCompletesFinalReadyStepAndContinuesTheSameTurn() throws Exception {
        CountDownLatch firstFinalSamplingStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstFinalSampling = new CountDownLatch(1);
        AtomicInteger invocation = new AtomicInteger();
        List<List<ModelMessage>> observed = new CopyOnWriteArrayList<>();
        ModelGateway model = (request, cancellation) -> {
            observed.add(List.copyOf(request.messages()));
            if (invocation.getAndIncrement() == 0) {
                firstFinalSamplingStarted.countDown();
                try {
                    assertTrue(releaseFirstFinalSampling.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("测试等待最终响应采样被中断", interrupted);
                }
                return finalStep("first answer");
            }
            return finalStep("steered answer");
        };

        try (Fixture fixture = new Fixture(model, List.of(), 4)) {
            UUID threadId = fixture.createThread();
            var started = fixture.runtime.submitTurn(new RunTurnCommand(threadId, "fresh"));
            assertTrue(firstFinalSamplingStarted.await(5, TimeUnit.SECONDS));

            var steered = fixture.runtime.submitTurn(new RunTurnCommand(threadId, "steer"));
            assertEquals(SubmissionDisposition.STEERED, steered.disposition());
            releaseFirstFinalSampling.countDown();
            RunTurnResult result = started.taskHandle().completion().get(5, TimeUnit.SECONDS);

            assertEquals("steered answer", result.finalText());
            assertEquals(List.of("fresh"), userMessageContents(observed.get(0)));
            assertEquals(List.of("fresh", "steer"), userMessageContents(observed.get(1)));
            assertEquals(
                    List.of(StepStatus.COMPLETED, StepStatus.COMPLETED),
                    fixture.store.listSteps(result.taskId()).stream()
                            .map(AgentStep::status)
                            .toList()
            );
            assertEquals(2, fixture.store.findTask(result.taskId()).orElseThrow().lastCompletedStep());
            assertEquals(
                    1L,
                    fixture.store.listItems(threadId).stream()
                            .filter(item -> item.type() == AgentItemType.TURN_COMPLETED)
                            .count()
            );
        } finally {
            releaseFirstFinalSampling.countDown();
        }
    }

    @Test
    void recoveryAllocatesTheNextSequenceAfterAnAbortedSamplingStep() throws Exception {
        AtomicInteger modelCalls = new AtomicInteger();
        ModelGateway model = (request, cancellation) -> {
            modelCalls.incrementAndGet();
            assertEquals(2, request.stepNumber());
            return finalStep("recovered");
        };

        try (Fixture fixture = new Fixture(model, List.of(), 4)) {
            AgentTask task = fixture.createUnscheduledTask("resume");
            fixture.prepareIncompleteStep(task, StepStatus.MODEL_RUNNING, List.of());

            RunTurnResult result = fixture.runtime.recoverAbandonedTasks().getFirst()
                    .completion().get(5, TimeUnit.SECONDS);

            assertEquals("recovered", result.finalText());
            assertEquals(1, modelCalls.get());
            assertEquals(List.of(1, 2), fixture.store.listSteps(task.id()).stream()
                    .map(AgentStep::sequence)
                    .toList());
            assertEquals(StepStatus.ABORTED, fixture.store.listSteps(task.id()).get(0).status());
        }
    }

    @Test
    void recoveryFinalizesPersistedFinalResponseWithoutCallingTheModelAgain() throws Exception {
        AtomicInteger modelCalls = new AtomicInteger();
        ModelGateway model = (request, cancellation) -> {
            modelCalls.incrementAndGet();
            throw new AssertionError("FINAL_READY 恢复不得再次调用模型");
        };

        try (Fixture fixture = new Fixture(model, List.of(), 4)) {
            AgentTask task = fixture.createUnscheduledTask("finish recovery");
            AgentStep step = fixture.prepareIncompleteStep(
                    task,
                    StepStatus.MODEL_RUNNING,
                    List.of(new TranscriptWrite(
                            UUID.randomUUID(), TranscriptEntryType.USER,
                            null, null, null, "finish recovery", fixture.clock.instant()
                    ))
            );
            assertTrue(fixture.store.persistModelOutputBatch(new ModelOutputBatch(
                    task.id(), step.id(), task.attempt(), StepStatus.MODEL_RUNNING,
                    StepStatus.FINAL_READY,
                    List.of(
                            new TranscriptWrite(
                                    UUID.randomUUID(), TranscriptEntryType.ASSISTANT_TEXT,
                                    null, null, null, "persisted ", fixture.clock.instant()
                            ),
                            new TranscriptWrite(
                                    UUID.randomUUID(), TranscriptEntryType.ASSISTANT_TEXT,
                                    null, null, null, "answer", fixture.clock.instant()
                            )
                    ),
                    List.of(),
                    fixture.clock.instant()
            )));

            RunTurnResult result = fixture.runtime.recoverAbandonedTasks().getFirst()
                    .completion().get(5, TimeUnit.SECONDS);

            assertEquals("persisted answer", result.finalText());
            assertEquals(0, modelCalls.get());
            assertEquals(StepStatus.COMPLETED, fixture.store.findStep(step.id()).orElseThrow().status());
            assertEquals(1, fixture.store.findTask(task.id()).orElseThrow().lastCompletedStep());
            assertEquals(TaskStatus.COMPLETED, result.taskStatus());
            assertEquals(
                    List.of(AgentItemType.STEP_COMPLETED, AgentItemType.TURN_COMPLETED),
                    fixture.store.listItems(task.threadId()).stream()
                            .filter(item -> item.type() == AgentItemType.STEP_COMPLETED
                                    || item.type() == AgentItemType.TURN_COMPLETED)
                            .map(item -> item.type())
                            .toList()
            );
        }
    }

    @Test
    void 模型配置漂移使用稳定错误码且不会调用供应商() throws Exception {
        AtomicInteger providerCalls = new AtomicInteger();
        ModelRef modelRef = new ModelRef("fake", "test");
        MutableModelInfoCatalog catalog = new MutableModelInfoCatalog(new ModelInfo(
                modelRef,
                ModelProtocol.FAKE,
                ModelCapabilities.compatibleDefault(),
                "测试基础指令 A",
                "profile-a",
                "route-a"
        ));
        ModelGateway model = (request, cancellation) -> {
            providerCalls.incrementAndGet();
            return finalStep("不应调用");
        };

        try (Fixture fixture = new Fixture(
                model, List.of(), 4, WorldStateProvider.fixed("test-workspace"), catalog
        )) {
            AgentTask task = fixture.createUnscheduledTask("drift");
            catalog.replace(new ModelInfo(
                    modelRef,
                    ModelProtocol.FAKE,
                    ModelCapabilities.compatibleDefault(),
                    "测试基础指令 A",
                    "profile-a",
                    "route-b"
            ));

            RunTurnResult result = fixture.scheduler.submit(task.id())
                    .completion().get(5, TimeUnit.SECONDS);

            assertEquals(TaskStatus.FAILED, result.taskStatus());
            assertEquals("MODEL_CONFIGURATION_DRIFT", result.errorCode());
            assertEquals(0, providerCalls.get());
        }
    }

    @Test
    void 不兼容恢复节点不会在校验前抢占任务租约() {
        ModelRef modelRef = new ModelRef("fake", "test");
        MutableModelInfoCatalog catalog = new MutableModelInfoCatalog(new ModelInfo(
                modelRef,
                ModelProtocol.FAKE,
                ModelCapabilities.compatibleDefault(),
                "测试基础指令 A",
                "profile-a",
                "route-a"
        ));

        try (Fixture fixture = new Fixture(
                (request, cancellation) -> finalStep("不应调用"),
                List.of(),
                4,
                WorldStateProvider.fixed("test-workspace"),
                catalog
        )) {
            AgentTask task = fixture.createUnscheduledTask("recover elsewhere");
            catalog.replace(new ModelInfo(
                    modelRef,
                    ModelProtocol.FAKE,
                    ModelCapabilities.compatibleDefault(),
                    "测试基础指令 A",
                    "profile-b",
                    "route-a"
            ));

            assertTrue(fixture.runtime.recoverAbandonedTasks().isEmpty());
            AgentTask unchanged = fixture.store.findTask(task.id()).orElseThrow();
            assertEquals(1, unchanged.attempt());
            assertEquals(TaskStatus.QUEUED, unchanged.status());
            assertEquals(null, unchanged.leaseOwner());
        }
    }

    private static String messageContent(ModelMessage message) {
        if (message instanceof dev.infinityagent.model.message.UserModelMessage user) {
            return user.content();
        }
        throw new AssertionError("预期用户角色消息，实际为：" + message.getClass().getSimpleName());
    }

    private static List<String> userMessageContents(List<ModelMessage> messages) {
        List<String> contents = new ArrayList<>();
        for (ModelMessage message : messages) {
            if (message instanceof dev.infinityagent.model.message.UserModelMessage user) {
                contents.add(user.content());
            }
        }
        return List.copyOf(contents);
    }

    private static ModelStep toolStep(ModelToolCallOutput call) {
        return new ModelStep(List.of(call), ModelStopReason.TOOL_CALLS, ModelUsage.unknown());
    }

    private static ModelStep finalStep(String text) {
        return new ModelStep(
                List.of(new ModelTextOutput(text)),
                ModelStopReason.FINAL,
                ModelUsage.unknown()
        );
    }

    private static final class EchoTool implements AgentTool {
        private static final ToolDefinition DEFINITION = new ToolDefinition(
                "echo",
                "Returns the provided text.",
                "{\"type\":\"object\"}",
                ToolSideEffect.READ_ONLY,
                ToolRisk.LOW
        );

        @Override
        public ToolDefinition definition() {
            return DEFINITION;
        }

        @Override
        public ToolResult execute(ToolCall call, ToolContext context) {
            context.cancellationSignal().throwIfCancellationRequested();
            String marker = "\"text\":\"";
            int start = call.argumentsJson().indexOf(marker);
            if (start < 0) {
                return ToolResult.modelVisibleFailure(
                        call.callId(), "INVALID_ARGUMENTS", "text is required"
                );
            }
            int valueStart = start + marker.length();
            int end = call.argumentsJson().indexOf('"', valueStart);
            return ToolResult.success(call.callId(), call.argumentsJson().substring(valueStart, end));
        }
    }

    /** 提供测试期间可热更新的模型目录，用于构造恢复节点配置漂移。 */
    private static final class MutableModelInfoCatalog implements ModelInfoCatalog {
        private final AtomicReference<ModelInfo> current;

        /** 创建并保存初始模型信息。 */
        private MutableModelInfoCatalog(ModelInfo initial) {
            current = new AtomicReference<>(initial);
        }

        /** 替换当前节点模型信息。 */
        private void replace(ModelInfo replacement) {
            current.set(replacement);
        }

        /** 返回当前节点为指定模型登记的信息。 */
        @Override
        public ModelInfo require(ModelRef modelRef) {
            ModelInfo value = current.get();
            if (!value.modelRef().equals(modelRef)) {
                throw new IllegalArgumentException("测试模型引用不匹配");
            }
            return value;
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        private final Clock clock = Clock.systemUTC();
        private final ExecutorService toolExecutor = Executors.newVirtualThreadPerTaskExecutor();
        private final AgentTaskScheduler scheduler;
        private final AgentRuntime runtime;

        private Fixture(ModelGateway model, List<? extends AgentTool> tools, int maxSteps) {
            this(
                    model,
                    tools,
                    maxSteps,
                    WorldStateProvider.fixed("test-workspace"),
                    defaultModelCatalog()
            );
        }

        private Fixture(
                ModelGateway model,
                List<? extends AgentTool> tools,
                int maxSteps,
                WorldStateProvider worldState
        ) {
            this(model, tools, maxSteps, worldState, defaultModelCatalog());
        }

        /** 使用显式模型目录创建测试 Runtime，以验证配置漂移和恢复节点兼容性。 */
        private Fixture(
                ModelGateway model,
                List<? extends AgentTool> tools,
                int maxSteps,
                WorldStateProvider worldState,
                ModelInfoCatalog modelCatalog
        ) {
            AgentHarnessConfig config = new AgentHarnessConfig(
                    maxSteps,
                    4096,
                    true,
                    1,
                    Duration.ofMillis(1),
                    Duration.ofMillis(5),
                    Duration.ofMillis(100),
                    Duration.ofSeconds(5),
                    2,
                    8
            );
            ToolRegistry registry = new ToolRegistry(tools);
            StepContextFactory stepFactory = new StepContextFactory(worldState, registry);
            ModelInvocationRuntime modelRuntime = new ModelInvocationRuntime(
                    model,
                    store,
                    clock,
                    config.modelMaxRetries(),
                    config.retryInitialDelay(),
                    config.retryMaximumDelay(),
                    Sleeper.system()
            );
            ToolCallRuntime toolRuntime = new ToolCallRuntime(
                    store,
                    worldState,
                    ToolAuthorizationRuntime.trustCatalogForTests(),
                    toolExecutor,
                    clock
            );
            AgentHarness harness = new AgentHarness(
                    store,
                    stepFactory,
                    modelCatalog,
                    modelRuntime,
                    toolRuntime,
                    clock,
                    List.of(new RegularSessionTask())
            );
            scheduler = new AgentTaskScheduler(store, harness, clock, config);
            runtime = new AgentRuntime(store, scheduler, modelCatalog, config, clock);
        }

        /** 创建 Fixture 默认使用的确定性 Fake 模型目录。 */
        private static ModelInfoCatalog defaultModelCatalog() {
            ModelRef modelRef = new ModelRef("fake", "test");
            return new StaticModelInfoCatalog(Map.of(
                    modelRef,
                    new ModelInfo(
                            modelRef,
                            ModelProtocol.FAKE,
                            ModelCapabilities.compatibleDefault(),
                            "测试基础指令",
                            "default-v1",
                            "default-route-v1"
                    )
            ));
        }

        private UUID createThread() {
            UUID threadId = UUID.randomUUID();
            store.createThread(threadId, new ModelRef("fake", "test"), clock.instant());
            return threadId;
        }

        private AgentTask createUnscheduledTask(String input) {
            UUID threadId = createThread();
            return runtime.createTask(new RunTurnCommand(threadId, input));
        }

        private AgentStep prepareIncompleteStep(
                AgentTask task,
                StepStatus status,
                List<TranscriptWrite> transcripts
        ) {
            Instant now = clock.instant();
            WorldStateSnapshot snapshot = WorldStateSnapshot.stable("revision-1");
            AgentStep step = new AgentStep(
                    UUID.randomUUID(), task.id(), 1, task.attempt(), status,
                    "snapshot-1", "catalog-1", snapshot.hash(), snapshot.workspaceRevision(),
                    now, now
            );
            assertTrue(store.prepareModelStep(
                    task.threadId(), task.turnId(), task.id(), task.attempt(),
                    new ModelStepPreparation(step, snapshot, transcripts, List.of(), now)
            ));
            return step;
        }

        @Override
        public void close() {
            runtime.close();
            toolExecutor.shutdownNow();
        }
    }
}
