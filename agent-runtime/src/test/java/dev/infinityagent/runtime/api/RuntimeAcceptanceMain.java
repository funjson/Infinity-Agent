package dev.infinityagent.runtime.api;


import dev.infinityagent.runtime.config.AgentHarnessConfig;
import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.event.EventPayloads;
import dev.infinityagent.runtime.harness.AgentHarness;
import dev.infinityagent.runtime.harness.RegularSessionTask;
import dev.infinityagent.runtime.model.ModelInvocationRuntime;
import dev.infinityagent.runtime.scheduler.AgentTaskScheduler;
import dev.infinityagent.runtime.scheduler.TaskHandle;
import dev.infinityagent.runtime.step.StepContextFactory;
import dev.infinityagent.runtime.step.StepContextSnapshot;
import dev.infinityagent.runtime.step.ToolCatalogProvider;
import dev.infinityagent.runtime.step.TurnContextSnapshot;
import dev.infinityagent.runtime.step.WorldStateProvider;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.store.InMemoryAgentStateStore;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.store.ItemWrite;
import dev.infinityagent.runtime.store.ModelStepPreparation;
import dev.infinityagent.runtime.store.TaskInterruptionOutcome;
import dev.infinityagent.runtime.store.TaskInterruptionRequest;
import dev.infinityagent.runtime.store.TranscriptWrite;
import dev.infinityagent.runtime.submission.SubmissionDisposition;
import dev.infinityagent.runtime.submission.SubmissionReceipt;
import dev.infinityagent.runtime.support.Hashing;
import dev.infinityagent.runtime.tool.ToolCallRuntime;
import dev.infinityagent.runtime.tool.ToolAuthorizationRuntime;
import dev.infinityagent.runtime.tool.ToolRegistry;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.domain.tool.ToolExecutionRecord;
import dev.infinityagent.domain.tool.ToolExecutionStatus;
import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.turn.TurnStatus;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelTextOutput;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.model.output.ModelProviderStateOutput;
import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.message.DeveloperModelMessage;
import dev.infinityagent.model.message.ToolResultMessage;
import dev.infinityagent.model.message.UserModelMessage;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.info.StaticModelInfoCatalog;
import dev.infinityagent.model.protocol.ModelProtocol;
import dev.infinityagent.model.fake.gateway.ScriptedModelGateway;
import dev.infinityagent.tool.AgentTool;
import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;
import dev.infinityagent.tool.definition.ToolDefinition;
import dev.infinityagent.tool.exception.ToolExecutionException;
import dev.infinityagent.tool.exception.ToolFailureKind;
import dev.infinityagent.tool.definition.ToolIdempotency;
import dev.infinityagent.tool.definition.ToolParallelism;
import dev.infinityagent.tool.execution.ToolResult;
import dev.infinityagent.tool.definition.ToolRisk;
import dev.infinityagent.tool.definition.ToolSideEffect;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 不依赖第三方测试框架的 V3 Runtime 验收套件。
 *
 * <p>该类可以直接通过 {@code javac/java} 编译和执行，用于在 Maven Central 或 Docker
 * 不可用时验证核心运行时语义。正常开发环境仍需通过 Maven、JUnit 与 MySQL
 * Testcontainers 对相同契约执行真实依赖链验收。</p>
 */
public final class RuntimeAcceptanceMain {
    private static final ModelRef MODEL = new ModelRef("fake", "runtime-harness");
    private static final ModelInfo MODEL_INFO = new ModelInfo(
            MODEL,
            ModelProtocol.FAKE,
            ModelCapabilities.compatibleDefault(),
            "测试基础指令",
            "default-v1",
            "default-route-v1"
    );
    private static final Clock CLOCK = Clock.systemUTC();
    private static int passed;

    private RuntimeAcceptanceMain() {
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        run("模型—工具—模型基础闭环", RuntimeAcceptanceMain::basicToolLoop);
        run("模型混合输出保持全局顺序", RuntimeAcceptanceMain::mixedModelOutputKeepsGlobalOrder);
        run("可重试模型异常", RuntimeAcceptanceMain::modelRetry);
        run("模型可见工具错误", RuntimeAcceptanceMain::modelVisibleToolFailure);
        run("非法工具参数保持模型可见", RuntimeAcceptanceMain::malformedToolArguments);
        run("并行安全工具重叠执行且结果有序", RuntimeAcceptanceMain::parallelTools);
        run("排他工具形成全局屏障", RuntimeAcceptanceMain::exclusiveToolBarrier);
        run("同一轮次吸收 Steer 输入", RuntimeAcceptanceMain::steering);
        run("协作式中断", RuntimeAcceptanceMain::interruption);
        run("工作区漂移阻止写操作", RuntimeAcceptanceMain::workspaceDrift);
        run("幂等工具崩溃恢复", RuntimeAcceptanceMain::idempotentRecovery);
        run("非幂等恢复要求人工对账", RuntimeAcceptanceMain::nonIdempotentRecovery);
        run("工具目录漂移阻止旧步骤重放", RuntimeAcceptanceMain::catalogDriftRecovery);
        run("世界状态漂移阻止未完成步骤重放", RuntimeAcceptanceMain::worldStateDriftRecovery);
        run("不可重试模型异常终结任务", RuntimeAcceptanceMain::nonRetryableModelFailure);
        run("最大输出响应保留完成片段并禁止工具", RuntimeAcceptanceMain::maxOutputFailsWithoutTools);
        run("失败响应保留完成片段并禁止工具", RuntimeAcceptanceMain::failedResponseFailsWithoutTools);
        run("幂等工具超时保持模型可见", RuntimeAcceptanceMain::toolTimeout);
        run("拒绝重复工具调用标识", RuntimeAcceptanceMain::duplicateToolCallIds);
        run("调度准入实施有界背压", RuntimeAcceptanceMain::schedulerBackpressure);
        run("排队任务等待容量期间持续续租", RuntimeAcceptanceMain::queuedTaskLeaseStaysLive);
        run("恢复抢占立即携带有效租约", RuntimeAcceptanceMain::recoveryClaimCarriesLease);
        run("等待工具栅栏不消耗处理超时", RuntimeAcceptanceMain::gateWaitDoesNotConsumeTimeout);
        run("致命工具批次关闭全部同批调用", RuntimeAcceptanceMain::fatalBatchClosesSiblings);
        run("强制取消只产生一个持久化终态", RuntimeAcceptanceMain::forcedCancellation);
        run("晚到工具成功不能覆盖未知结果", RuntimeAcceptanceMain::lateToolCompletionCannotOverwriteUnknown);
        run("跨实例提交注入活动轮次", RuntimeAcceptanceMain::crossInstanceSteering);
        run("跨实例并发 START 竞争收敛为一次 Steer", RuntimeAcceptanceMain::concurrentStartBecomesSteer);
        run("租约持有者观察远端中断", RuntimeAcceptanceMain::remoteInterruption);
        run("中断期间重启补齐为已终止", RuntimeAcceptanceMain::restartDuringInterruption);
        run("步骤精确持久化世界状态分区", RuntimeAcceptanceMain::worldStateSnapshotPersistence);
        run("后续步骤只注入变化世界状态分区", RuntimeAcceptanceMain::worldStateDiffOnlyChangedSections);

        System.out.println("S4 RUNTIME 验收通过：" + passed + " 个用例");
    }

    private static void basicToolLoop() {
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueStep(toolStep("call-1", "echo", "{\"text\":\"hello\"}"))
                .enqueue(request -> {
                    ToolResultMessage result = request.messages().stream()
                            .filter(ToolResultMessage.class::isInstance)
                            .map(ToolResultMessage.class::cast)
                            .findFirst()
                            .orElseThrow();
                    check(result.success(), "echo result should be successful");
                    checkEquals("hello", result.output(), "echo output");
                    return finalStep("done");
                });
        try (Fixture fixture = new Fixture(model, List.of(new EchoTool()))) {
            UUID threadId = fixture.createThread();
            RunTurnResult result = fixture.runtime.runTurn(new RunTurnCommand(threadId, "start"));

            checkEquals(TaskStatus.COMPLETED, result.taskStatus(), "task status");
            checkEquals(ThreadStatus.IDLE, result.threadStatus(), "thread status");
            checkEquals("done", result.finalText(), "final text");
            Set<AgentItemType> eventTypes = fixture.store.listItems(threadId).stream()
                    .map(item -> item.type())
                    .collect(java.util.stream.Collectors.toSet());
            check(eventTypes.containsAll(Set.of(
                    AgentItemType.TASK_QUEUED,
                    AgentItemType.TASK_STARTED,
                    AgentItemType.STEP_STARTED,
                    AgentItemType.TOOL_CALL,
                    AgentItemType.TOOL_STARTED,
                    AgentItemType.TOOL_RESULT,
                    AgentItemType.STEP_COMPLETED,
                    AgentItemType.TURN_COMPLETED
            )), "lifecycle events are incomplete: " + eventTypes);
        }
    }

    /** 验证文本、工具和 Provider State 不会因分类处理而改变供应商原始顺序。 */
    private static void mixedModelOutputKeepsGlobalOrder() {
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueStep(new ModelStep(
                        List.of(
                                new ModelTextOutput("前置文本"),
                                new ModelToolCallOutput(
                                        "ordered-call", "echo", "{\"text\":\"ok\"}"
                                ),
                                new ModelProviderStateOutput(
                                        MODEL.providerId(),
                                        ModelProtocol.FAKE,
                                        "ordered-state",
                                        "{}",
                                        true
                                ),
                                new ModelTextOutput("后置文本")
                        ),
                        ModelStopReason.TOOL_CALLS,
                        ModelUsage.unknown()
                ))
                .enqueueStep(finalStep("最终文本"));
        try (Fixture fixture = new Fixture(model, List.of(new EchoTool()))) {
            UUID threadId = fixture.createThread();
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(threadId, "验证模型输出顺序")
            );

            List<TranscriptEntryType> relevantTypes = fixture.store
                    .listTaskTranscript(result.taskId())
                    .stream()
                    .map(TranscriptEntry::type)
                    .filter(type -> type == TranscriptEntryType.ASSISTANT_TEXT
                            || type == TranscriptEntryType.ASSISTANT_TOOL_CALL
                            || type == TranscriptEntryType.PROVIDER_STATE
                            || type == TranscriptEntryType.TOOL_RESULT)
                    .toList();
            checkEquals(
                    List.of(
                            TranscriptEntryType.ASSISTANT_TEXT,
                            TranscriptEntryType.ASSISTANT_TOOL_CALL,
                            TranscriptEntryType.PROVIDER_STATE,
                            TranscriptEntryType.ASSISTANT_TEXT,
                            TranscriptEntryType.TOOL_RESULT,
                            TranscriptEntryType.ASSISTANT_TEXT
                    ),
                    relevantTypes,
                    "模型混合输出顺序"
            );
        }
    }

    private static void modelRetry() {
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueFailure(new ModelException(
                        ModelErrorKind.RETRYABLE_TRANSPORT,
                        "transient disconnect"
                ))
                .enqueueStep(finalStep("recovered"));
        try (Fixture fixture = new Fixture(model, List.of())) {
            UUID threadId = fixture.createThread();
            RunTurnResult result = fixture.runtime.runTurn(new RunTurnCommand(threadId, "retry"));

            checkEquals("recovered", result.finalText(), "retry final text");
            long retries = fixture.store.listItems(threadId).stream()
                    .filter(item -> item.type() == AgentItemType.MODEL_RETRY)
                    .count();
            checkEquals(1L, retries, "retry event count");
            checkEquals(2, model.requests().size(), "model attempt count");
            checkEquals(1, model.requests().get(0).modelAttempt(), "first model attempt");
            checkEquals(2, model.requests().get(1).modelAttempt(), "second model attempt");
        }
    }

    private static void modelVisibleToolFailure() {
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueStep(toolStep("call-fail", "recoverable_failure", "{}"))
                .enqueue(request -> {
                    ToolResultMessage result = request.messages().stream()
                            .filter(ToolResultMessage.class::isInstance)
                            .map(ToolResultMessage.class::cast)
                            .findFirst()
                            .orElseThrow();
                    check(!result.success(), "failure must be visible to model");
                    check(result.output().contains("EXPECTED_FAILURE"), "safe error code missing");
                    return finalStep("model recovered");
                });
        try (Fixture fixture = new Fixture(model, List.of(new RecoverableFailureTool()))) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "handle tool failure")
            );
            checkEquals(TaskStatus.COMPLETED, result.taskStatus(), "recoverable tool failure status");
            checkEquals("model recovered", result.finalText(), "recoverable final text");
        }
    }

    private static void malformedToolArguments() {
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueStep(toolStep("call-invalid", "strict_json", "not-json"))
                .enqueue(request -> {
                    ToolResultMessage result = request.messages().stream()
                            .filter(ToolResultMessage.class::isInstance)
                            .map(ToolResultMessage.class::cast)
                            .findFirst()
                            .orElseThrow();
                    check(!result.success(), "malformed arguments must be visible as a tool failure");
                    check(
                            result.output().contains("INVALID_ARGUMENTS"),
                            "malformed argument error code missing"
                    );
                    return finalStep("arguments corrected");
                });
        try (Fixture fixture = new Fixture(model, List.of(new StrictJsonTool()))) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "exercise malformed arguments")
            );
            checkEquals(TaskStatus.COMPLETED, result.taskStatus(), "malformed argument task status");
            ToolExecutionRecord execution = fixture.store
                    .listToolExecutions(result.taskId())
                    .getFirst();
            checkEquals("not-json", execution.argumentsJson(), "raw arguments must be preserved");
            checkEquals(ToolExecutionStatus.FAILED, execution.status(), "argument tool status");
        }
    }

    private static void parallelTools() {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        DelayTool tool = new DelayTool(
                "parallel_delay",
                ToolParallelism.PARALLEL_SAFE,
                active,
                maxActive
        );
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueStep(new ModelStep(
                        List.of(
                                new ModelToolCallOutput(
                                        "slow",
                                        "parallel_delay",
                                        "{\"value\":\"first\",\"delayMs\":160}"
                                ),
                                new ModelToolCallOutput(
                                        "fast",
                                        "parallel_delay",
                                        "{\"value\":\"second\",\"delayMs\":20}"
                                )
                        ),
                        ModelStopReason.TOOL_CALLS,
                        ModelUsage.unknown()
                ))
                .enqueueStep(finalStep("parallel complete"));
        try (Fixture fixture = new Fixture(model, List.of(tool))) {
            UUID threadId = fixture.createThread();
            RunTurnResult result = fixture.runtime.runTurn(new RunTurnCommand(threadId, "parallel"));
            checkEquals(TaskStatus.COMPLETED, result.taskStatus(), "parallel task status");
            check(maxActive.get() >= 2, "parallel-safe tools did not overlap");

            List<String> resultOrder = fixture.store.listThreadTranscript(threadId).stream()
                    .filter(entry -> entry.type() == TranscriptEntryType.TOOL_RESULT)
                    .map(TranscriptEntry::callId)
                    .toList();
            checkEquals(List.of("slow", "fast"), resultOrder, "model order must be preserved");
        }
    }

    private static void exclusiveToolBarrier() {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        DelayTool tool = new DelayTool(
                "exclusive_delay",
                ToolParallelism.EXCLUSIVE,
                active,
                maxActive
        );
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueStep(new ModelStep(
                        List.of(
                                new ModelToolCallOutput(
                                        "one",
                                        "exclusive_delay",
                                        "{\"value\":\"one\",\"delayMs\":80}"
                                ),
                                new ModelToolCallOutput(
                                        "two",
                                        "exclusive_delay",
                                        "{\"value\":\"two\",\"delayMs\":80}"
                                )
                        ),
                        ModelStopReason.TOOL_CALLS,
                        ModelUsage.unknown()
                ))
                .enqueueStep(finalStep("exclusive complete"));
        try (Fixture fixture = new Fixture(model, List.of(tool))) {
            fixture.runtime.runTurn(new RunTurnCommand(fixture.createThread(), "exclusive"));
            checkEquals(1, maxActive.get(), "exclusive calls overlapped");
        }
    }

    private static void steering() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueBlocking(entered, release, finalStep("first response"))
                .enqueue(request -> {
                    List<String> users = request.messages().stream()
                            .filter(UserModelMessage.class::isInstance)
                            .map(UserModelMessage.class::cast)
                            .map(UserModelMessage::content)
                            .toList();
                    checkEquals(List.of("first input", "steer input"), users, "steer transcript");
                    return finalStep("steered response");
                });
        try (Fixture fixture = new Fixture(model, List.of())) {
            UUID threadId = fixture.createThread();
            SubmissionReceipt first = fixture.runtime.submitTurn(
                    new RunTurnCommand(threadId, "first input")
            );
            check(entered.await(2, TimeUnit.SECONDS), "first model request did not start");
            SubmissionReceipt steer = fixture.runtime.submitTurn(
                    new RunTurnCommand(threadId, "steer input")
            );
            checkEquals(SubmissionDisposition.STEERED, steer.disposition(), "steer disposition");
            checkEquals(first.taskId(), steer.taskId(), "steer task identity");
            checkEquals(first.turnId(), steer.turnId(), "steer turn identity");
            release.countDown();

            RunTurnResult result = first.taskHandle().completion().get(3, TimeUnit.SECONDS);
            checkEquals("steered response", result.finalText(), "steered final response");
            checkEquals(2, model.requests().size(), "steer should cause another sampling step");
        }
    }

    private static void interruption() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueBlocking(entered, release, finalStep("must not complete"));
        try (Fixture fixture = new Fixture(model, List.of())) {
            UUID threadId = fixture.createThread();
            SubmissionReceipt receipt = fixture.runtime.submitTurn(
                    new RunTurnCommand(threadId, "block")
            );
            check(entered.await(2, TimeUnit.SECONDS), "blocking model did not start");
            check(fixture.runtime.interruptThread(threadId), "interrupt was not accepted");
            RunTurnResult result = receipt.taskHandle().completion().get(3, TimeUnit.SECONDS);

            checkEquals(TaskStatus.ABORTED, result.taskStatus(), "interrupted task status");
            check(result.interrupted(), "interrupted flag");
            boolean marker = fixture.store.listThreadTranscript(threadId).stream()
                    .filter(entry -> entry.type() == TranscriptEntryType.CONTEXT)
                    .anyMatch(entry -> entry.content().contains("<turn_aborted>")
                            && entry.content().contains("用户主动中断")
                            && entry.content().contains("可能仍在后台继续")
                            && entry.content().contains("</turn_aborted>"));
            check(marker, "interruption marker was not persisted");
            checkEquals(
                    AgentItemType.TURN_INTERRUPTED,
                    fixture.store.listItems(threadId).getLast().type(),
                    "terminal interruption event"
            );
        } finally {
            release.countDown();
        }
    }

    private static void workspaceDrift() {
        AtomicReference<String> revision = new AtomicReference<>("rev-1");
        AtomicInteger executed = new AtomicInteger();
        WorldStateProvider world = ignored -> WorldStateSnapshot.stable(revision.get());
        AgentTool mutation = new MutationTool("write", executed, ToolIdempotency.IDEMPOTENT);
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueue(request -> {
                    revision.set("external-rev-2");
                    return toolStep("write-1", "write", "{}");
                })
                .enqueue(request -> {
                    ToolResultMessage result = request.messages().stream()
                            .filter(ToolResultMessage.class::isInstance)
                            .map(ToolResultMessage.class::cast)
                            .findFirst()
                            .orElseThrow();
                    check(!result.success(), "stale mutation should fail");
                    check(result.output().contains("STALE_STEP_CONTEXT"), "stale error missing");
                    return finalStep("resampled safely");
                });
        try (Fixture fixture = new Fixture(model, List.of(mutation), world, null)) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "mutate")
            );
            checkEquals(TaskStatus.COMPLETED, result.taskStatus(), "drift handling status");
            checkEquals(0, executed.get(), "stale mutation executed");
        }
    }

    private static void idempotentRecovery() throws Exception {
        AtomicInteger executions = new AtomicInteger();
        AgentTool tool = new MutationTool("recoverable_write", executions, ToolIdempotency.IDEMPOTENT);
        ScriptedModelGateway model = new ScriptedModelGateway().enqueueStep(finalStep("recovered"));
        try (Fixture fixture = new Fixture(model, List.of(tool))) {
            UUID threadId = fixture.createThread();
            AbandonedTask abandoned = fixture.createAbandonedToolTask(
                    threadId,
                    tool,
                    "recover-call",
                    "{}"
            );
            List<TaskHandle> recovered = fixture.runtime.recoverAbandonedTasks();
            checkEquals(1, recovered.size(), "recovered task count");
            RunTurnResult result = recovered.getFirst().completion().get(3, TimeUnit.SECONDS);

            checkEquals(TaskStatus.COMPLETED, result.taskStatus(), "idempotent recovery status");
            checkEquals(1, executions.get(), "idempotent tool retry count");
            ToolExecutionRecord execution = fixture.store
                    .findToolExecution(abandoned.task.id(), "recover-call")
                    .orElseThrow();
            checkEquals(2, execution.attempt(), "tool retry attempt");
            checkEquals(ToolExecutionStatus.SUCCEEDED, execution.status(), "tool recovery status");
        }
    }

    private static void nonIdempotentRecovery() {
        AtomicInteger executions = new AtomicInteger();
        AgentTool tool = new MutationTool(
                "unsafe_write",
                executions,
                ToolIdempotency.NON_IDEMPOTENT
        );
        ScriptedModelGateway model = new ScriptedModelGateway();
        try (Fixture fixture = new Fixture(model, List.of(tool))) {
            UUID threadId = fixture.createThread();
            AbandonedTask abandoned = fixture.createAbandonedToolTask(
                    threadId,
                    tool,
                    "unsafe-call",
                    "{}"
            );
            List<TaskHandle> recovered = fixture.runtime.recoverAbandonedTasks();

            checkEquals(0, recovered.size(), "unsafe recovery should not be scheduled");
            checkEquals(
                    TaskStatus.RECONCILIATION_REQUIRED,
                    fixture.store.findTask(abandoned.task.id()).orElseThrow().status(),
                    "unsafe recovery status"
            );
            checkEquals(0, executions.get(), "unsafe tool was retried");
        }
    }

    private static void catalogDriftRecovery() throws Exception {
        AtomicReference<ToolRegistry> catalog = new AtomicReference<>();
        AtomicInteger executions = new AtomicInteger();
        AgentTool original = new MutationTool(
                "catalog_write",
                executions,
                ToolIdempotency.IDEMPOTENT
        );
        catalog.set(new ToolRegistry(List.of(original)));
        ToolCatalogProvider dynamicCatalog = (turn, world) -> catalog.get().capture(turn, world);
        ScriptedModelGateway model = new ScriptedModelGateway();
        try (Fixture fixture = new Fixture(
                model,
                dynamicCatalog,
                WorldStateProvider.fixed("rev-1"),
                null
        )) {
            UUID threadId = fixture.createThread();
            AbandonedTask abandoned = fixture.createAbandonedToolTask(
                    threadId,
                    original,
                    "catalog-call",
                    "{}"
            );
            catalog.set(new ToolRegistry(List.of(new EchoTool())));
            List<TaskHandle> recovered = fixture.runtime.recoverAbandonedTasks();
            checkEquals(1, recovered.size(), "catalog drift task should enter harness");
            RunTurnResult result = recovered.getFirst().completion().get(3, TimeUnit.SECONDS);

            checkEquals(
                    TaskStatus.RECONCILIATION_REQUIRED,
                    result.taskStatus(),
                    "catalog drift recovery status"
            );
            checkEquals(0, executions.get(), "tool executed under a different catalog");
            checkEquals(
                    TaskStatus.RECONCILIATION_REQUIRED,
                    fixture.store.findTask(abandoned.task.id()).orElseThrow().status(),
                    "durable catalog drift status"
            );
        }
    }

    /**
     * 验证恢复未完成 Step 时使用该 Step 的持久化世界状态修订校验当前环境。
     *
     * <p>Task 创建时不再保存初始修订；只有已经进入模型采样并持久化的 Step 才形成
     * 可用于工具重放的世界状态基线。</p>
     */
    private static void worldStateDriftRecovery() throws Exception {
        AtomicReference<String> revision = new AtomicReference<>("rev-1");
        AtomicInteger executions = new AtomicInteger();
        AgentTool tool = new MutationTool(
                "world_state_write",
                executions,
                ToolIdempotency.IDEMPOTENT
        );
        WorldStateProvider dynamicWorldState = ignored -> WorldStateSnapshot.stable(
                revision.get()
        );
        ScriptedModelGateway model = new ScriptedModelGateway();
        try (Fixture fixture = new Fixture(
                model,
                new ToolRegistry(List.of(tool)),
                dynamicWorldState,
                null
        )) {
            UUID threadId = fixture.createThread();
            AbandonedTask abandoned = fixture.createAbandonedToolTask(
                    threadId,
                    tool,
                    "world-state-call",
                    "{}"
            );
            revision.set("rev-2");
            List<TaskHandle> recovered = fixture.runtime.recoverAbandonedTasks();
            checkEquals(1, recovered.size(), "world state drift task should enter harness");
            RunTurnResult result = recovered.getFirst().completion().get(3, TimeUnit.SECONDS);

            checkEquals(
                    TaskStatus.RECONCILIATION_REQUIRED,
                    result.taskStatus(),
                    "world state drift recovery status"
            );
            checkEquals(0, executions.get(), "tool executed under a different world state");
            checkEquals(
                    TaskStatus.RECONCILIATION_REQUIRED,
                    fixture.store.findTask(abandoned.task.id()).orElseThrow().status(),
                    "durable world state drift status"
            );
        }
    }


    private static void nonRetryableModelFailure() {
        ScriptedModelGateway model = new ScriptedModelGateway().enqueueFailure(
                new ModelException(ModelErrorKind.INVALID_REQUEST, "invalid provider request")
        );
        try (Fixture fixture = new Fixture(model, List.of())) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "invalid request")
            );
            checkEquals(TaskStatus.FAILED, result.taskStatus(), "model failure task status");
            checkEquals("MODEL_INVALID_REQUEST", result.errorCode(), "model failure code");
            checkEquals(1, model.requests().size(), "non-retryable model call count");
        }
    }

    /** 验证达到输出上限时只持久化安全完成项，并以稳定错误码失败。 */
    private static void maxOutputFailsWithoutTools() {
        verifyTerminatedModelResponse(
                ModelStopReason.MAX_OUTPUT,
                "MODEL_MAX_OUTPUT_REACHED",
                "模型输出达到上限，当前响应未完整结束"
        );
    }

    /** 验证供应商失败终态不重试、不派发工具，并保留完成的诊断输出。 */
    private static void failedResponseFailsWithoutTools() {
        verifyTerminatedModelResponse(
                ModelStopReason.FAILED,
                "MODEL_RESPONSE_FAILED",
                "模型供应商报告当前响应失败"
        );
    }

    /**
     * 复用同一场景验证两个非正常模型终态的 Runtime 不变量。
     *
     * <p>文本和 Provider State 属于已经完成的响应事实；工具调用则可能缺少完整参数，
     * 必须被丢弃且不能跨过工具派发边界。</p>
     */
    private static void verifyTerminatedModelResponse(
            ModelStopReason stopReason,
            String expectedErrorCode,
            String expectedSafeMessage
    ) {
        ScriptedModelGateway model = new ScriptedModelGateway().enqueueStep(new ModelStep(
                List.of(
                        new ModelTextOutput("已完成的部分文本"),
                        new ModelProviderStateOutput(
                                MODEL.providerId(),
                                ModelProtocol.FAKE,
                                "completed_state",
                                "{\"state\":\"completed\"}",
                                true
                        ),
                        new ModelToolCallOutput(
                                "must-not-run",
                                "echo",
                                "{\"text\":\"unsafe\"}"
                        )
                ),
                stopReason,
                ModelUsage.unknown()
        ));
        try (Fixture fixture = new Fixture(model, List.of(new EchoTool()))) {
            UUID threadId = fixture.createThread();
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(threadId, "验证模型非正常终态")
            );

            checkEquals(TaskStatus.FAILED, result.taskStatus(), "终止响应任务状态");
            checkEquals(expectedErrorCode, result.errorCode(), "终止响应错误码");
            checkEquals(1, model.requests().size(), "终止响应不得自动重新采样");
            checkEquals(
                    StepStatus.FAILED,
                    fixture.store.listSteps(result.taskId()).getFirst().status(),
                    "终止响应 Step 状态"
            );
            List<TranscriptEntry> taskTranscript = fixture.store.listTaskTranscript(result.taskId());
            check(taskTranscript.stream().anyMatch(entry ->
                    entry.type() == TranscriptEntryType.ASSISTANT_TEXT
                            && "已完成的部分文本".equals(entry.content())),
                    "已完成文本没有持久化");
            check(taskTranscript.stream().anyMatch(entry ->
                    entry.type() == TranscriptEntryType.PROVIDER_STATE
                            && "{\"state\":\"completed\"}".equals(entry.content())),
                    "已完成 Provider State 没有持久化");
            check(taskTranscript.stream().noneMatch(entry ->
                    entry.type() == TranscriptEntryType.ASSISTANT_TOOL_CALL),
                    "非正常响应中的工具调用不应进入 Transcript");
            check(fixture.store.listToolExecutions(result.taskId()).isEmpty(),
                    "非正常响应中的工具不得派发");
            check(fixture.store.listItems(threadId).stream()
                            .filter(item -> item.type() == AgentItemType.ERROR)
                            .anyMatch(item -> item.payload().contains(expectedErrorCode)
                                    && item.payload().contains(expectedSafeMessage)),
                    "稳定错误事件缺失或包含非安全说明");
        }
    }

    private static void toolTimeout() {
        AtomicBoolean interrupted = new AtomicBoolean();
        AgentTool tool = new TimeoutTool(interrupted);
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueStep(toolStep("timeout-call", "timeout", "{}"))
                .enqueue(request -> {
                    ToolResultMessage result = request.messages().stream()
                            .filter(ToolResultMessage.class::isInstance)
                            .map(ToolResultMessage.class::cast)
                            .findFirst()
                            .orElseThrow();
                    check(!result.success(), "timeout should be model-visible");
                    check(result.output().contains("TOOL_TIMEOUT"), "timeout code missing");
                    return finalStep("timeout handled");
                });
        try (Fixture fixture = new Fixture(model, List.of(tool))) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "run timeout tool")
            );
            checkEquals(TaskStatus.COMPLETED, result.taskStatus(), "timeout recovery status");
            checkEquals("timeout handled", result.finalText(), "timeout final text");
            check(interrupted.get(), "timed-out tool did not receive interruption");
        }
    }

    private static void duplicateToolCallIds() {
        ScriptedModelGateway model = new ScriptedModelGateway().enqueueStep(new ModelStep(
                List.of(
                        new ModelToolCallOutput("duplicate", "echo", "{\"text\":\"one\"}"),
                        new ModelToolCallOutput("duplicate", "echo", "{\"text\":\"two\"}")
                ),
                ModelStopReason.TOOL_CALLS,
                ModelUsage.unknown()
        ));
        try (Fixture fixture = new Fixture(model, List.of(new EchoTool()))) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "duplicate tool ids")
            );
            checkEquals(TaskStatus.FAILED, result.taskStatus(), "duplicate call task status");
            checkEquals("FATAL_TOOL_ERROR", result.errorCode(), "duplicate call error code");
            checkEquals(0, fixture.store.listToolExecutions(result.taskId()).size(),
                    "duplicate call batch must not dispatch tools");
        }
    }

    private static void schedulerBackpressure() throws Exception {
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ModelGateway model = (request, signal) -> {
            firstEntered.countDown();
            while (release.getCount() > 0) {
                signal.throwIfCancellationRequested();
                try {
                    release.await(20, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    signal.throwIfCancellationRequested();
                    throw new IllegalStateException("model wait interrupted", interrupted);
                }
            }
            return finalStep("capacity released");
        };
        AgentHarnessConfig config = new AgentHarnessConfig(
                4,
                1024,
                true,
                0,
                Duration.ofMillis(1),
                Duration.ofMillis(1),
                Duration.ofMillis(50),
                Duration.ofSeconds(2),
                1,
                1
        );
        try (Fixture fixture = new Fixture(model, List.of(), WorldStateProvider.fixed("rev-1"), config)) {
            SubmissionReceipt first = fixture.runtime.submitTurn(
                    new RunTurnCommand(fixture.createThread(), "first")
            );
            check(firstEntered.await(2, TimeUnit.SECONDS), "first task did not start");
            SubmissionReceipt second = fixture.runtime.submitTurn(
                    new RunTurnCommand(fixture.createThread(), "second")
            );
            RunTurnCommand rejected = new RunTurnCommand(fixture.createThread(), "third");
            boolean rejectedByCapacity = false;
            try {
                fixture.runtime.submitTurn(rejected);
            } catch (RejectedExecutionException expected) {
                rejectedByCapacity = true;
            }
            check(rejectedByCapacity, "third task was not rejected by bounded admission");
            checkEquals(
                    TaskStatus.CANCELLED,
                    fixture.store.findTask(rejected.taskId()).orElseThrow().status(),
                    "rejected allocation status"
            );
            release.countDown();
            checkEquals(TaskStatus.COMPLETED,
                    first.taskHandle().completion().get(3, TimeUnit.SECONDS).taskStatus(),
                    "first capacity task status");
            checkEquals(TaskStatus.COMPLETED,
                    second.taskHandle().completion().get(3, TimeUnit.SECONDS).taskStatus(),
                    "second capacity task status");
        } finally {
            release.countDown();
        }
    }

    private static void queuedTaskLeaseStaysLive() throws Exception {
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ModelGateway model = (request, signal) -> {
            firstEntered.countDown();
            while (release.getCount() > 0) {
                signal.throwIfCancellationRequested();
                try {
                    release.await(20, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    signal.throwIfCancellationRequested();
                    throw new IllegalStateException("model capacity wait interrupted", interrupted);
                }
            }
            return finalStep("lease protected");
        };
        AgentHarnessConfig config = new AgentHarnessConfig(
                4,
                1024,
                true,
                0,
                Duration.ofMillis(1),
                Duration.ofMillis(1),
                Duration.ofMillis(50),
                Duration.ofMillis(300),
                1,
                2
        );
        try (Fixture fixture = new Fixture(model, List.of(), WorldStateProvider.fixed("rev-1"), config)) {
            SubmissionReceipt first = fixture.runtime.submitTurn(
                    new RunTurnCommand(fixture.createThread(), "occupy execution capacity")
            );
            check(firstEntered.await(2, TimeUnit.SECONDS), "capacity holder did not start");
            SubmissionReceipt queued = fixture.runtime.submitTurn(
                    new RunTurnCommand(fixture.createThread(), "wait with durable lease")
            );

            AgentTask initial = fixture.store.findTask(queued.taskId()).orElseThrow();
            check(initial.leaseOwner() != null, "queued task has no lease owner");
            Instant initialExpiry = initial.leaseExpiresAt();
            Instant deadline = CLOCK.instant().plusSeconds(2);
            AgentTask renewed = initial;
            while (!renewed.leaseExpiresAt().isAfter(initialExpiry) && CLOCK.instant().isBefore(deadline)) {
                Thread.sleep(20);
                renewed = fixture.store.findTask(queued.taskId()).orElseThrow();
            }
            Instant observedAt = CLOCK.instant();
            check(renewed.leaseExpiresAt().isAfter(initialExpiry), "queued task lease was not renewed");
            check(renewed.hasLiveLease(observedAt), "queued task lease expired while legitimately queued");
            check(
                    fixture.store.findRecoverableTasks(observedAt).stream()
                            .noneMatch(task -> task.id().equals(queued.taskId())),
                    "queued task was incorrectly exposed to restart recovery"
            );

            release.countDown();
            checkEquals(
                    TaskStatus.COMPLETED,
                    first.taskHandle().completion().get(3, TimeUnit.SECONDS).taskStatus(),
                    "capacity holder status"
            );
            checkEquals(
                    TaskStatus.COMPLETED,
                    queued.taskHandle().completion().get(3, TimeUnit.SECONDS).taskStatus(),
                    "queued task status"
            );
        } finally {
            release.countDown();
        }
    }

    private static void recoveryClaimCarriesLease() {
        ScriptedModelGateway model = new ScriptedModelGateway();
        try (Fixture fixture = new Fixture(model, List.of())) {
            UUID threadId = fixture.createThread();
            AgentTask task = fixture.runtime.createTask(
                    new RunTurnCommand(threadId, "claim abandoned task")
            );
            check(fixture.store.startTaskAttempt(
                    task.id(),
                    task.attempt(),
                    Set.of(TaskStatus.QUEUED),
                    new ItemWrite(
                            UUID.randomUUID(), AgentItemType.TASK_STARTED, "{}", CLOCK.instant()
                    ),
                    new ItemWrite(
                            UUID.randomUUID(), AgentItemType.TURN_STARTED, "{}", CLOCK.instant()
                    ),
                    CLOCK.instant()
            ), "recovery candidate did not start");

            Instant now = CLOCK.instant();
            Instant expiresAt = now.plusSeconds(5);
            AgentTask claimed = fixture.store.beginTaskRecovery(
                    task.id(),
                    task.attempt(),
                    "recovery-test-owner",
                    now,
                    expiresAt,
                    new ItemWrite(
                            UUID.randomUUID(), AgentItemType.RECOVERY_STARTED, "{}", now
                    )
            ).orElseThrow();

            checkEquals(TaskStatus.RECOVERING, claimed.status(), "recovery claim status");
            checkEquals(task.attempt() + 1, claimed.attempt(), "recovery attempt");
            checkEquals("recovery-test-owner", claimed.leaseOwner(), "recovery lease owner");
            checkEquals(expiresAt, claimed.leaseExpiresAt(), "recovery lease expiry");
            check(claimed.hasLiveLease(now), "recovery claim did not receive a live lease");
            check(
                    fixture.store.findRecoverableTasks(now).stream()
                            .noneMatch(candidate -> candidate.id().equals(task.id())),
                    "atomically claimed task remained recoverable"
            );
        }
    }

    private static void gateWaitDoesNotConsumeTimeout() {
        CountDownLatch holderEntered = new CountDownLatch(1);
        ExecutorService controlledExecutor = new SecondTaskBeforeFirstExecutor(holderEntered);
        AgentTool quick = new TimeoutSensitiveQuickTool();
        AgentTool holder = new ExclusiveGateHolderTool(holderEntered, Duration.ofMillis(150));
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueStep(new ModelStep(
                        List.of(
                                new ModelToolCallOutput("quick", "timeout_sensitive_quick", "{}"),
                                new ModelToolCallOutput("holder", "exclusive_gate_holder", "{}")
                        ),
                        ModelStopReason.TOOL_CALLS,
                        ModelUsage.unknown()
                ))
                .enqueue(request -> {
                    List<ToolResultMessage> results = request.messages().stream()
                            .filter(ToolResultMessage.class::isInstance)
                            .map(ToolResultMessage.class::cast)
                            .toList();
                    checkEquals(2, results.size(), "gate timeout result count");
                    checkEquals("quick", results.get(0).callId(), "gate timeout result order 0");
                    check(results.get(0).success(), "gate-waiting quick tool timed out before admission");
                    checkEquals("holder", results.get(1).callId(), "gate timeout result order 1");
                    check(results.get(1).success(), "exclusive holder failed");
                    return finalStep("gate timeout separated");
                });
        try (Fixture fixture = new Fixture(
                new InMemoryAgentStateStore(),
                model,
                new ToolRegistry(List.of(quick, holder)),
                WorldStateProvider.fixed("rev-1"),
                null,
                controlledExecutor
        )) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "separate queue and execution timeout")
            );
            checkEquals(TaskStatus.COMPLETED, result.taskStatus(), "gate timeout task status");
            checkEquals("gate timeout separated", result.finalText(), "gate timeout final text");
        }
    }

    private static void fatalBatchClosesSiblings() throws Exception {
        CountDownLatch siblingEntered = new CountDownLatch(1);
        CountDownLatch siblingRelease = new CountDownLatch(1);
        AgentTool fatal = new FatalAfterSiblingStartsTool(siblingEntered);
        AgentTool sibling = new BlockingParallelTool(siblingEntered, siblingRelease);
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueStep(new ModelStep(
                        List.of(
                                new ModelToolCallOutput("fatal", "fatal_after_sibling", "{}"),
                                new ModelToolCallOutput("sibling", "blocking_parallel", "{}")
                        ),
                        ModelStopReason.TOOL_CALLS,
                        ModelUsage.unknown()
                ));
        try (Fixture fixture = new Fixture(model, List.of(fatal, sibling))) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "fatal batch")
            );
            checkEquals(TaskStatus.FAILED, result.taskStatus(), "fatal batch task status");
            List<ToolExecutionRecord> executions = fixture.store.listToolExecutions(result.taskId());
            checkEquals(2, executions.size(), "fatal batch execution count");
            check(
                    executions.stream().noneMatch(execution ->
                            execution.status() == ToolExecutionStatus.PLANNED
                                    || execution.status() == ToolExecutionStatus.RUNNING),
                    "fatal batch left an open tool execution: " + executions
            );
            checkEquals(
                    ToolExecutionStatus.FAILED,
                    fixture.store.findToolExecution(result.taskId(), "fatal").orElseThrow().status(),
                    "fatal invocation status"
            );
            checkEquals(
                    ToolExecutionStatus.UNKNOWN,
                    fixture.store.findToolExecution(result.taskId(), "sibling").orElseThrow().status(),
                    "dispatched sibling status"
            );
        } finally {
            siblingRelease.countDown();
        }
    }

    private static void forcedCancellation() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ModelGateway model = (request, signal) -> {
            entered.countDown();
            while (release.getCount() > 0) {
                try {
                    release.await(20, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignored) {
                    // 故意忽略线程中断，用于验证调度器会在宽限期结束后升级为强制终止。
                }
            }
            return finalStep("late completion");
        };
        AgentHarnessConfig config = new AgentHarnessConfig(
                4,
                1024,
                true,
                0,
                Duration.ofMillis(1),
                Duration.ofMillis(1),
                Duration.ofMillis(20),
                Duration.ofSeconds(2),
                1,
                4
        );
        try (Fixture fixture = new Fixture(model, List.of(), WorldStateProvider.fixed("rev-1"), config)) {
            UUID threadId = fixture.createThread();
            SubmissionReceipt receipt = fixture.runtime.submitTurn(
                    new RunTurnCommand(threadId, "ignore cancellation")
            );
            check(entered.await(2, TimeUnit.SECONDS), "uncooperative model did not start");
            check(fixture.runtime.interruptTask(receipt.taskId()), "forced interrupt not accepted");
            RunTurnResult result = receipt.taskHandle().completion().get(2, TimeUnit.SECONDS);
            checkEquals(TaskStatus.ABORTED, result.taskStatus(), "forced abort status");
            release.countDown();
            Thread.sleep(50);
            long terminalEvents = fixture.store.listItems(threadId).stream()
                    .map(item -> item.type())
                    .filter(type -> type == AgentItemType.TURN_COMPLETED
                            || type == AgentItemType.TURN_INTERRUPTED
                            || type == AgentItemType.ERROR)
                    .count();
            checkEquals(1L, terminalEvents, "terminal event count after cancellation race");
        } finally {
            release.countDown();
        }
    }

    private static void lateToolCompletionCannotOverwriteUnknown() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch returned = new CountDownLatch(1);
        AgentTool tool = new UncooperativeMutationTool(entered, release, returned);
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueueStep(toolStep("late-tool", "uncooperative_mutation", "{}"));
        AgentHarnessConfig config = new AgentHarnessConfig(
                4,
                1024,
                true,
                0,
                Duration.ofMillis(1),
                Duration.ofMillis(1),
                Duration.ofMillis(20),
                Duration.ofSeconds(2),
                1,
                4
        );
        try (Fixture fixture = new Fixture(
                model,
                List.of(tool),
                WorldStateProvider.fixed("rev-1"),
                config
        )) {
            UUID threadId = fixture.createThread();
            SubmissionReceipt receipt = fixture.runtime.submitTurn(
                    new RunTurnCommand(threadId, "run uncooperative mutation")
            );
            check(entered.await(2, TimeUnit.SECONDS), "uncooperative tool did not start");
            check(fixture.runtime.interruptTask(receipt.taskId()), "tool task interrupt not accepted");
            RunTurnResult result = receipt.taskHandle().completion().get(2, TimeUnit.SECONDS);
            checkEquals(TaskStatus.ABORTED, result.taskStatus(), "late tool task status");
            checkEquals(
                    ToolExecutionStatus.UNKNOWN,
                    fixture.store.findToolExecution(receipt.taskId(), "late-tool")
                            .orElseThrow()
                            .status(),
                    "dispatched tool must be unknown after force abort"
            );

            release.countDown();
            check(returned.await(2, TimeUnit.SECONDS), "late tool did not return after release");
            Thread.sleep(100);

            ToolExecutionRecord durable = fixture.store
                    .findToolExecution(receipt.taskId(), "late-tool")
                    .orElseThrow();
            checkEquals(
                    ToolExecutionStatus.UNKNOWN,
                    durable.status(),
                    "late success overwrote unknown durable outcome"
            );
            long lateResults = fixture.store.listItems(threadId).stream()
                    .filter(item -> item.type() == AgentItemType.TOOL_RESULT)
                    .count();
            checkEquals(0L, lateResults, "late tool emitted a terminal result after task abort");
        } finally {
            release.countDown();
        }
    }

    private static void crossInstanceSteering() throws Exception {
        InMemoryAgentStateStore shared = new InMemoryAgentStateStore();
        CountDownLatch firstRequestEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstRequest = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        ModelGateway ownerModel = (request, signal) -> {
            int call = calls.incrementAndGet();
            if (call == 1) {
                firstRequestEntered.countDown();
                while (releaseFirstRequest.getCount() > 0) {
                    signal.throwIfCancellationRequested();
                    try {
                        releaseFirstRequest.await(20, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        signal.throwIfCancellationRequested();
                        throw new IllegalStateException("owner model wait interrupted", interrupted);
                    }
                }
                return finalStep("first visible answer");
            }
            boolean sawSteer = request.messages().stream()
                    .filter(UserModelMessage.class::isInstance)
                    .map(UserModelMessage.class::cast)
                    .anyMatch(message -> message.content().equals("remote steer"));
            check(sawSteer, "lease owner did not receive cross-instance steer input");
            return finalStep("steer applied");
        };
        AgentHarnessConfig config = new AgentHarnessConfig(
                6,
                1024,
                true,
                0,
                Duration.ofMillis(1),
                Duration.ofMillis(1),
                Duration.ofMillis(100),
                Duration.ofMillis(500),
                1,
                8
        );
        try (Fixture owner = new Fixture(
                    shared, ownerModel, List.of(), WorldStateProvider.fixed("rev-1"), config
                );
                Fixture remote = new Fixture(
                    shared, (request, signal) -> finalStep("unused"), List.of(),
                    WorldStateProvider.fixed("rev-1"), config
                )) {
            UUID threadId = owner.createThread();
            SubmissionReceipt started = owner.runtime.submitTurn(
                    new RunTurnCommand(threadId, "initial request")
            );
            check(firstRequestEntered.await(2, TimeUnit.SECONDS), "owner task did not start");

            SubmissionReceipt steered = remote.runtime.submitTurn(
                    new RunTurnCommand(threadId, "remote steer")
            );
            checkEquals(SubmissionDisposition.STEERED, steered.disposition(), "steer disposition");
            checkEquals(started.taskId(), steered.taskId(), "steer targeted another task");
            check(!steered.taskHandle().isLocal(), "remote steer returned a local completion handle");
            checkEquals(1, shared.listSteps(started.taskId()).size(), "steer allocated another step early");

            releaseFirstRequest.countDown();
            RunTurnResult completed = started.taskHandle().completion().get(3, TimeUnit.SECONDS);
            checkEquals("steer applied", completed.finalText(), "steered final answer");
            checkEquals(2, calls.get(), "steer should cause exactly one follow-up sampling step");
            long turnCount = shared.listItems(threadId).stream()
                    .filter(item -> item.type() == AgentItemType.TURN_STARTED)
                    .count();
            checkEquals(1L, turnCount, "cross-instance steer created a second turn");
        } finally {
            releaseFirstRequest.countDown();
        }
    }

    /**
     * 验证两个 JVM 视角同时判断“没有 Active Turn”时，Store 只允许一个 START 胜出，
     * 竞争失败方依据显式活动槽位裁决重读并只投递一次 Steer。
     */
    private static void concurrentStartBecomesSteer() throws Exception {
        InMemoryAgentStateStore durableStore = new InMemoryAgentStateStore();
        CountDownLatch activeTaskCreationEntered = new CountDownLatch(2);
        CountDownLatch firstSamplingEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstSampling = new CountDownLatch(1);
        AtomicInteger modelCalls = new AtomicInteger();
        ModelGateway model = (request, signal) -> {
            if (modelCalls.getAndIncrement() == 0) {
                firstSamplingEntered.countDown();
                try {
                    check(releaseFirstSampling.await(2, TimeUnit.SECONDS),
                            "winner sampling was not released");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("并发 START 测试等待被中断", interrupted);
                }
            }
            return finalStep("concurrent submission completed");
        };
        AgentHarnessConfig config = new AgentHarnessConfig(
                4, 1024, true, 0,
                Duration.ofMillis(1), Duration.ofMillis(1),
                Duration.ofMillis(100), Duration.ofMillis(500), 1, 8
        );

        AgentStateStore firstNodeStore = activeCreationBarrier(
                durableStore,
                activeTaskCreationEntered
        );
        AgentStateStore secondNodeStore = activeCreationBarrier(
                durableStore,
                activeTaskCreationEntered
        );
        try (Fixture firstNode = new Fixture(
                    firstNodeStore, model, new ToolRegistry(List.of()),
                    WorldStateProvider.fixed("rev-1"), config
                );
                Fixture secondNode = new Fixture(
                    secondNodeStore, model, new ToolRegistry(List.of()),
                    WorldStateProvider.fixed("rev-1"), config
                );
                ExecutorService submitters = Executors.newFixedThreadPool(2)) {
            UUID threadId = UUID.randomUUID();
            durableStore.createThread(threadId, MODEL, CLOCK.instant());
            RunTurnCommand firstCommand = new RunTurnCommand(threadId, "first concurrent input");
            RunTurnCommand secondCommand = new RunTurnCommand(threadId, "second concurrent input");

            Future<SubmissionReceipt> firstReceipt = submitters.submit(
                    () -> firstNode.runtime.submitTurn(firstCommand)
            );
            Future<SubmissionReceipt> secondReceipt = submitters.submit(
                    () -> secondNode.runtime.submitTurn(secondCommand)
            );
            SubmissionReceipt left = firstReceipt.get(3, TimeUnit.SECONDS);
            SubmissionReceipt right = secondReceipt.get(3, TimeUnit.SECONDS);

            checkEquals(
                    Set.of(SubmissionDisposition.STARTED, SubmissionDisposition.STEERED),
                    Set.of(left.disposition(), right.disposition()),
                    "concurrent submission dispositions"
            );
            checkEquals(left.taskId(), right.taskId(), "concurrent submissions targeted different tasks");
            checkEquals(left.turnId(), right.turnId(), "concurrent submissions targeted different turns");
            check(
                    durableStore.findTask(firstCommand.taskId()).isPresent()
                            ^ durableStore.findTask(secondCommand.taskId()).isPresent(),
                    "exactly one provisional task must be persisted"
            );
            check(
                    durableStore.findTurn(firstCommand.turnId()).isPresent()
                            ^ durableStore.findTurn(secondCommand.turnId()).isPresent(),
                    "exactly one provisional turn must be persisted"
            );
            checkEquals(1L, durableStore.listItems(threadId).stream()
                    .filter(item -> item.type() == AgentItemType.TASK_QUEUED)
                    .count(), "concurrent START created multiple queued tasks");

            check(firstSamplingEntered.await(2, TimeUnit.SECONDS), "winner task did not sample");
            releaseFirstSampling.countDown();
            SubmissionReceipt started = left.disposition() == SubmissionDisposition.STARTED
                    ? left : right;
            started.taskHandle().completion().get(3, TimeUnit.SECONDS);
        } finally {
            releaseFirstSampling.countDown();
        }
    }

    /**
     * 创建只在 {@code createActiveTask} 前等待两个节点会合的 Store 代理。
     *
     * <p>代理不改变任何持久化语义，只稳定构造两个 Submission Loop 首次都读到空活动槽位的
     * 竞态；委托实现抛出的显式异常会原样传播，不能被反射包装改变类型。</p>
     */
    private static AgentStateStore activeCreationBarrier(
            AgentStateStore delegate,
            CountDownLatch entered
    ) {
        return (AgentStateStore) Proxy.newProxyInstance(
                AgentStateStore.class.getClassLoader(),
                new Class<?>[]{AgentStateStore.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("createActiveTask")) {
                        entered.countDown();
                        if (!entered.await(2, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("两个节点没有同时进入 Active Turn 事务");
                        }
                    }
                    try {
                        return method.invoke(delegate, arguments);
                    } catch (InvocationTargetException invocationFailure) {
                        throw invocationFailure.getCause();
                    }
                }
        );
    }

    private static void remoteInterruption() throws Exception {
        InMemoryAgentStateStore shared = new InMemoryAgentStateStore();
        CountDownLatch entered = new CountDownLatch(1);
        ModelGateway ownerModel = (request, signal) -> {
            entered.countDown();
            while (true) {
                signal.throwIfCancellationRequested();
                try {
                    Thread.sleep(20);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    signal.throwIfCancellationRequested();
                    throw new IllegalStateException("owner model interrupted", interrupted);
                }
            }
        };
        AgentHarnessConfig config = new AgentHarnessConfig(
                4,
                1024,
                true,
                0,
                Duration.ofMillis(1),
                Duration.ofMillis(1),
                Duration.ofMillis(50),
                Duration.ofMillis(300),
                1,
                8
        );
        try (Fixture owner = new Fixture(
                    shared, ownerModel, List.of(), WorldStateProvider.fixed("rev-1"), config
                );
                Fixture remote = new Fixture(
                    shared, (request, signal) -> finalStep("unused"), List.of(),
                    WorldStateProvider.fixed("rev-1"), config
                )) {
            UUID threadId = owner.createThread();
            SubmissionReceipt receipt = owner.runtime.submitTurn(
                    new RunTurnCommand(threadId, "wait for remote interruption")
            );
            check(entered.await(2, TimeUnit.SECONDS), "owner model did not start");
            check(remote.runtime.interruptTask(receipt.taskId()), "remote interrupt not accepted");

            RunTurnResult result = receipt.taskHandle().completion().get(3, TimeUnit.SECONDS);
            checkEquals(TaskStatus.ABORTED, result.taskStatus(), "remote interrupted task status");
            checkEquals(TurnStatus.ABORTED, result.turnStatus(), "remote interrupted turn status");
            long terminalEvents = shared.listItems(threadId).stream()
                    .map(item -> item.type())
                    .filter(type -> type == AgentItemType.TURN_COMPLETED
                            || type == AgentItemType.TURN_INTERRUPTED
                            || type == AgentItemType.ERROR)
                    .count();
            checkEquals(1L, terminalEvents, "remote interruption produced multiple terminal events");
        }
    }

    private static void restartDuringInterruption() {
        ScriptedModelGateway model = new ScriptedModelGateway();
        try (Fixture fixture = new Fixture(model, List.of())) {
            UUID threadId = fixture.createThread();
            AgentTask task = fixture.runtime.createTask(
                    new RunTurnCommand(threadId, "restart interruption")
            );
            check(fixture.store.startTaskAttempt(
                    task.id(),
                    task.attempt(),
                    Set.of(TaskStatus.QUEUED),
                    new ItemWrite(
                            UUID.randomUUID(), AgentItemType.TASK_STARTED, "{}", CLOCK.instant()
                    ),
                    new ItemWrite(
                            UUID.randomUUID(), AgentItemType.TURN_STARTED, "{}", CLOCK.instant()
                    ),
                    CLOCK.instant()
            ), "restart interruption task did not start");
            checkEquals(
                    TaskInterruptionOutcome.REQUESTED,
                    fixture.store.requestTaskInterruption(new TaskInterruptionRequest(
                            task.id(),
                            task.attempt(),
                            new ItemWrite(
                                    UUID.randomUUID(),
                                    AgentItemType.TASK_CANCELLATION_REQUESTED,
                                    EventPayloads.cancellationRequested(
                                            TaskAbortReason.USER_INTERRUPTED,
                                            "ACCEPTANCE_TEST"
                                    ),
                                    CLOCK.instant()
                            )
                    )),
                    "restart interruption request was not persisted"
            );

            checkEquals(0, fixture.runtime.recoverAbandonedTasks().size(),
                    "interrupting task must not be replayed");
            checkEquals(
                    TaskStatus.ABORTED,
                    fixture.store.findTask(task.id()).orElseThrow().status(),
                    "restart interruption status"
            );
            checkEquals(
                    AgentItemType.TURN_INTERRUPTED,
                    fixture.store.listItems(threadId).getLast().type(),
                    "restart interruption terminal event"
            );
        }
    }

    private static void worldStateSnapshotPersistence() {
        WorldStateSnapshot expected = WorldStateSnapshot.create(
                "repository-rev-1",
                List.of(
                        WorldStateSectionSnapshot.create(
                                "security-boundary",
                                "security-v1",
                                "安全边界"
                        ),
                        WorldStateSectionSnapshot.create(
                                "git-status",
                                "clean",
                                "branch=main"
                        )
                )
        );
        ScriptedModelGateway model = new ScriptedModelGateway().enqueueStep(finalStep("done"));
        try (Fixture fixture = new Fixture(model, List.of(), ignored -> expected, null)) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "capture world state")
            );
            AgentStep step = fixture.store.listSteps(result.taskId()).getFirst();
            WorldStateSnapshot persisted = fixture.store
                    .findWorldStateSnapshot(step.id())
                    .orElseThrow();

            checkEquals(expected.hash(), persisted.hash(), "世界状态整体指纹");
            checkEquals(expected.workspaceRevision(), persisted.workspaceRevision(), "工作区版本");
            checkEquals(expected.sections(), persisted.sections(), "世界状态分区");
        }
    }

    private static void worldStateDiffOnlyChangedSections() {
        WorldStateSnapshot first = WorldStateSnapshot.create(
                "repository-rev-1",
                List.of(
                        WorldStateSectionSnapshot.create(
                                "security-boundary",
                                "security-v1",
                                "安全边界保持不变"
                        ),
                        WorldStateSectionSnapshot.create(
                                "git-status",
                                "clean",
                                "changes=0"
                        )
                )
        );
        WorldStateSnapshot second = WorldStateSnapshot.create(
                "repository-rev-2",
                List.of(
                        WorldStateSectionSnapshot.create(
                                "security-boundary",
                                "security-v1",
                                "安全边界保持不变"
                        ),
                        WorldStateSectionSnapshot.create(
                                "git-status",
                                "modified",
                                "changes=1"
                        )
                )
        );
        AtomicReference<WorldStateSnapshot> current = new AtomicReference<>(first);
        ScriptedModelGateway model = new ScriptedModelGateway()
                .enqueue(request -> {
                    current.set(second);
                    return toolStep("read-1", "echo", "{\"text\":\"continue\"}");
                })
                .enqueue(request -> {
                    List<UserModelMessage> contextualMessages = request.messages().stream()
                            .filter(UserModelMessage.class::isInstance)
                            .map(UserModelMessage.class::cast)
                            .toList();
                    check(contextualMessages.size() >= 3, "缺少世界状态差异消息");
                    String latest = contextualMessages.getLast().content();
                    check(latest.contains("git-status"), "变化分区未注入");
                    check(latest.contains("changes=1"), "变化内容未注入");
                    check(!latest.contains("安全边界保持不变"), "稳定分区不应重复注入");
                    return finalStep("diff applied");
                });
        try (Fixture fixture = new Fixture(
                model,
                List.of(new EchoTool()),
                ignored -> current.get(),
                null
        )) {
            RunTurnResult result = fixture.runtime.runTurn(
                    new RunTurnCommand(fixture.createThread(), "observe context diff")
            );
            checkEquals("diff applied", result.finalText(), "差异上下文结果");
            checkEquals(2, fixture.store.listSteps(result.taskId()).size(), "步骤数量");
        }
    }

    private static ModelStep toolStep(String callId, String toolName, String argumentsJson) {
        return new ModelStep(
                List.of(new ModelToolCallOutput(callId, toolName, argumentsJson)),
                ModelStopReason.TOOL_CALLS,
                ModelUsage.unknown()
        );
    }

    private static ModelStep finalStep(String text) {
        return new ModelStep(
                List.of(new ModelTextOutput(text)),
                ModelStopReason.FINAL,
                ModelUsage.unknown()
        );
    }

    private static void run(String name, CheckedRunnable test) throws Exception {
        try {
            test.run();
            passed++;
            System.out.println("PASS  " + name);
        } catch (Throwable failure) {
            System.err.println("FAIL  " + name + ": " + failure);
            throw failure;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void checkEquals(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + " expected=" + expected + " actual=" + actual);
        }
    }

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }

    private static final class Fixture implements AutoCloseable {
        private final AgentStateStore store;
        private final WorldStateProvider worldStateProvider;
        private final ToolCatalogProvider toolCatalogProvider;
        private final ExecutorService toolExecutor;
        private final StepContextFactory stepContextFactory;
        private final AgentTaskScheduler scheduler;
        private final AgentRuntime runtime;

        private Fixture(ModelGateway model, List<? extends AgentTool> tools) {
            this(
                    new InMemoryAgentStateStore(),
                    model,
                    new ToolRegistry(tools),
                    WorldStateProvider.fixed("rev-1"),
                    null
            );
        }

        private Fixture(
                ModelGateway model,
                List<? extends AgentTool> tools,
                WorldStateProvider worldStateProvider,
                AgentHarnessConfig config
        ) {
            this(
                    new InMemoryAgentStateStore(),
                    model,
                    new ToolRegistry(tools),
                    worldStateProvider,
                    config
            );
        }

        private Fixture(
                AgentStateStore store,
                ModelGateway model,
                List<? extends AgentTool> tools,
                WorldStateProvider worldStateProvider,
                AgentHarnessConfig config
        ) {
            this(store, model, new ToolRegistry(tools), worldStateProvider, config);
        }

        private Fixture(
                ModelGateway model,
                ToolCatalogProvider toolCatalogProvider,
                WorldStateProvider worldStateProvider,
                AgentHarnessConfig requestedConfig
        ) {
            this(
                    new InMemoryAgentStateStore(),
                    model,
                    toolCatalogProvider,
                    worldStateProvider,
                    requestedConfig
            );
        }

        private Fixture(
                AgentStateStore store,
                ModelGateway model,
                ToolCatalogProvider toolCatalogProvider,
                WorldStateProvider worldStateProvider,
                AgentHarnessConfig requestedConfig
        ) {
            this(
                    store,
                    model,
                    toolCatalogProvider,
                    worldStateProvider,
                    requestedConfig,
                    Executors.newVirtualThreadPerTaskExecutor()
            );
        }

        private Fixture(
                AgentStateStore store,
                ModelGateway model,
                ToolCatalogProvider toolCatalogProvider,
                WorldStateProvider worldStateProvider,
                AgentHarnessConfig requestedConfig,
                ExecutorService toolExecutor
        ) {
            this.store = Objects.requireNonNull(store, "store must not be null");
            this.worldStateProvider = Objects.requireNonNull(
                    worldStateProvider,
                    "worldStateProvider must not be null"
            );
            this.toolCatalogProvider = Objects.requireNonNull(
                    toolCatalogProvider,
                    "toolCatalogProvider must not be null"
            );
            this.toolExecutor = Objects.requireNonNull(
                    toolExecutor,
                    "toolExecutor must not be null"
            );
            AgentHarnessConfig config = requestedConfig == null
                    ? new AgentHarnessConfig(
                            10,
                            4096,
                            true,
                            2,
                            Duration.ofMillis(1),
                            Duration.ofMillis(5),
                            Duration.ofMillis(100),
                            Duration.ofSeconds(2),
                            4,
                            32
                    )
                    : requestedConfig;
            this.stepContextFactory = new StepContextFactory(worldStateProvider, toolCatalogProvider);
            ModelInvocationRuntime modelRuntime = new ModelInvocationRuntime(
                    model,
                    store,
                    CLOCK,
                    config.modelMaxRetries(),
                    config.retryInitialDelay(),
                    config.retryMaximumDelay(),
                    (duration, signal) -> signal.throwIfCancellationRequested()
            );
            ToolCallRuntime toolRuntime = new ToolCallRuntime(
                    store,
                    worldStateProvider,
                    ToolAuthorizationRuntime.trustCatalogForTests(),
                    toolExecutor,
                    CLOCK
            );
            StaticModelInfoCatalog modelCatalog = new StaticModelInfoCatalog(Map.of(MODEL, MODEL_INFO));
            AgentHarness harness = new AgentHarness(
                    store,
                    stepContextFactory,
                    modelCatalog,
                    modelRuntime,
                    toolRuntime,
                    CLOCK,
                    List.of(new RegularSessionTask())
            );
            this.scheduler = new AgentTaskScheduler(store, harness, CLOCK, config);
            this.runtime = new AgentRuntime(
                    store, scheduler, modelCatalog, config, CLOCK
            );
        }

        private UUID createThread() {
            UUID id = UUID.randomUUID();
            store.createThread(id, MODEL, CLOCK.instant());
            return id;
        }

        private AbandonedTask createAbandonedToolTask(
                UUID threadId,
                AgentTool tool,
                String callId,
                String argumentsJson
        ) {
            RunTurnCommand command = new RunTurnCommand(threadId, "recover abandoned tool");
            AgentTask task = runtime.createTask(command);
            check(store.startTaskAttempt(
                    task.id(),
                    task.attempt(),
                    Set.of(TaskStatus.QUEUED),
                    new ItemWrite(
                            UUID.randomUUID(), AgentItemType.TASK_STARTED, "{}", CLOCK.instant()
                    ),
                    new ItemWrite(
                            UUID.randomUUID(), AgentItemType.TURN_STARTED, "{}", CLOCK.instant()
                    ),
                    CLOCK.instant()
            ), "abandoned tool task did not start");
            task = store.findTask(task.id()).orElseThrow();
            TurnContextSnapshot turn = TurnContextSnapshot.from(
                    task,
                    store.findTurn(task.turnId()).orElseThrow(),
                    MODEL_INFO
            );
            StepContextSnapshot snapshot = stepContextFactory.capture(turn, 1, task.attempt());
            AgentStep step = new AgentStep(
                    snapshot.stepId(),
                    task.id(),
                    1,
                    task.attempt(),
                    StepStatus.TOOLS_RUNNING,
                    snapshot.fingerprint(),
                    snapshot.toolCatalog().hash(),
                    snapshot.worldState().hash(),
                    snapshot.worldState().workspaceRevision(),
                    CLOCK.instant(),
                    CLOCK.instant()
            );
            check(store.prepareModelStep(
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    task.attempt(),
                    new ModelStepPreparation(
                            step,
                            snapshot.worldState(),
                            List.of(new TranscriptWrite(
                                    UUID.randomUUID(),
                                    TranscriptEntryType.ASSISTANT_TOOL_CALL,
                                    callId,
                                    tool.definition().name(),
                                    null,
                                    argumentsJson,
                                    CLOCK.instant()
                            )),
                            List.of(new ItemWrite(
                                    UUID.randomUUID(),
                                    AgentItemType.STEP_STARTED,
                                    "{}",
                                    CLOCK.instant()
                            )),
                            CLOCK.instant()
                    )
            ), "abandoned tool step was not prepared atomically");
            store.insertToolExecution(new ToolExecutionRecord(
                    UUID.randomUUID(),
                    task.threadId(),
                    task.turnId(),
                    task.id(),
                    task.attempt(),
                    step.id(),
                    0,
                    callId,
                    tool.definition().name(),
                    argumentsJson,
                    Hashing.sha256(argumentsJson),
                    snapshot.fingerprint(),
                    snapshot.worldState().workspaceRevision(),
                    tool.definition().idempotency().name(),
                    ToolExecutionStatus.RUNNING,
                    1,
                    null,
                    null,
                    null,
                    null,
                    null,
                    CLOCK.instant(),
                    CLOCK.instant()
            ));
            return new AbandonedTask(task, step);
        }

        @Override
        public void close() {
            runtime.close();
            toolExecutor.shutdownNow();
        }
    }

    private record AbandonedTask(AgentTask task, AgentStep step) {
    }

    private static final class EchoTool implements AgentTool {
        private static final ToolDefinition DEFINITION = new ToolDefinition(
                "echo",
                "Returns text from the raw JSON payload.",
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
            return ToolResult.success(call.callId(), jsonString(call.argumentsJson(), "text"));
        }
    }

    private static final class RecoverableFailureTool implements AgentTool {
        private static final ToolDefinition DEFINITION = new ToolDefinition(
                "recoverable_failure",
                "Returns a safe model-visible error.",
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
            return new ToolResult(
                    call.callId(),
                    false,
                    "",
                    "EXPECTED_FAILURE",
                    "The fixture requested a recoverable failure",
                    ToolFailureKind.MODEL_VISIBLE
            );
        }
    }

    private static final class StrictJsonTool implements AgentTool {
        private static final ToolDefinition DEFINITION = new ToolDefinition(
                "strict_json",
                "Accepts only a JSON object in this deterministic fixture.",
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
            String arguments = call.argumentsJson().trim();
            if (!arguments.startsWith("{") || !arguments.endsWith("}")) {
                throw new ToolExecutionException(
                        ToolFailureKind.MODEL_VISIBLE,
                        "INVALID_ARGUMENTS",
                        "arguments must be a JSON object"
                );
            }
            return ToolResult.success(call.callId(), "valid");
        }
    }

    private static final class DelayTool implements AgentTool {
        private final ToolDefinition definition;
        private final AtomicInteger active;
        private final AtomicInteger maxActive;

        private DelayTool(
                String name,
                ToolParallelism parallelism,
                AtomicInteger active,
                AtomicInteger maxActive
        ) {
            this.definition = new ToolDefinition(
                    name,
                    "Sleeps for a deterministic duration.",
                    "{\"type\":\"object\"}",
                    parallelism == ToolParallelism.PARALLEL_SAFE
                            ? ToolSideEffect.READ_ONLY
                            : ToolSideEffect.PROCESS_EXECUTION,
                    ToolRisk.LOW,
                    parallelism,
                    ToolIdempotency.IDEMPOTENT,
                    Duration.ofSeconds(2)
            );
            this.active = active;
            this.maxActive = maxActive;
        }

        @Override
        public ToolDefinition definition() {
            return definition;
        }

        @Override
        public ToolResult execute(ToolCall call, ToolContext context) {
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            try {
                long delay = jsonLong(call.argumentsJson(), "delayMs");
                long remaining = delay;
                while (remaining > 0) {
                    context.cancellationSignal().throwIfCancellationRequested();
                    long slice = Math.min(remaining, 20L);
                    Thread.sleep(slice);
                    remaining -= slice;
                }
                return ToolResult.success(
                        call.callId(),
                        jsonString(call.argumentsJson(), "value")
                );
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                context.cancellationSignal().throwIfCancellationRequested();
                throw new IllegalStateException("delay interrupted", interrupted);
            } finally {
                active.decrementAndGet();
            }
        }
    }


    private static final class TimeoutSensitiveQuickTool implements AgentTool {
        private static final ToolDefinition DEFINITION = new ToolDefinition(
                "timeout_sensitive_quick",
                "Completes quickly after admission to the tool execution gate.",
                "{\"type\":\"object\"}",
                ToolSideEffect.READ_ONLY,
                ToolRisk.LOW,
                ToolParallelism.PARALLEL_SAFE,
                ToolIdempotency.IDEMPOTENT,
                Duration.ofMillis(30)
        );

        @Override
        public ToolDefinition definition() {
            return DEFINITION;
        }

        @Override
        public ToolResult execute(ToolCall call, ToolContext context) {
            return ToolResult.success(call.callId(), "quick-after-admission");
        }
    }

    private static final class ExclusiveGateHolderTool implements AgentTool {
        private final CountDownLatch entered;
        private final Duration holdDuration;
        private final ToolDefinition definition = new ToolDefinition(
                "exclusive_gate_holder",
                "Holds the exclusive gate long enough to test dispatch timing.",
                "{\"type\":\"object\"}",
                ToolSideEffect.PROCESS_EXECUTION,
                ToolRisk.LOW,
                ToolParallelism.EXCLUSIVE,
                ToolIdempotency.IDEMPOTENT,
                Duration.ofSeconds(1)
        );

        private ExclusiveGateHolderTool(CountDownLatch entered, Duration holdDuration) {
            this.entered = entered;
            this.holdDuration = holdDuration;
        }

        @Override
        public ToolDefinition definition() {
            return definition;
        }

        @Override
        public ToolResult execute(ToolCall call, ToolContext context) {
            entered.countDown();
            long remaining = holdDuration.toMillis();
            while (remaining > 0L) {
                context.cancellationSignal().throwIfCancellationRequested();
                long slice = Math.min(remaining, 20L);
                try {
                    Thread.sleep(slice);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    context.cancellationSignal().throwIfCancellationRequested();
                    throw new IllegalStateException("gate holder interrupted", interrupted);
                }
                remaining -= slice;
            }
            return ToolResult.success(call.callId(), "holder-complete");
        }
    }

    private static final class FatalAfterSiblingStartsTool implements AgentTool {
        private static final ToolDefinition DEFINITION = new ToolDefinition(
                "fatal_after_sibling",
                "Returns a fatal result after its sibling has crossed the dispatch boundary.",
                "{\"type\":\"object\"}",
                ToolSideEffect.READ_ONLY,
                ToolRisk.LOW,
                ToolParallelism.PARALLEL_SAFE,
                ToolIdempotency.IDEMPOTENT,
                Duration.ofSeconds(2)
        );

        private final CountDownLatch siblingEntered;

        private FatalAfterSiblingStartsTool(CountDownLatch siblingEntered) {
            this.siblingEntered = siblingEntered;
        }

        @Override
        public ToolDefinition definition() {
            return DEFINITION;
        }

        @Override
        public ToolResult execute(ToolCall call, ToolContext context) {
            try {
                if (!siblingEntered.await(2, TimeUnit.SECONDS)) {
                    return ToolResult.fatal(
                            call.callId(),
                            "SIBLING_NOT_STARTED",
                            "Sibling did not cross the dispatch boundary"
                    );
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                context.cancellationSignal().throwIfCancellationRequested();
                throw new IllegalStateException("fatal fixture interrupted", interrupted);
            }
            return ToolResult.fatal(
                    call.callId(),
                    "FATAL_FIXTURE",
                    "Fatal fixture requested turn termination"
            );
        }
    }

    private static final class BlockingParallelTool implements AgentTool {
        private static final ToolDefinition DEFINITION = new ToolDefinition(
                "blocking_parallel",
                "Crosses dispatch and ignores interruption until the fixture releases it.",
                "{\"type\":\"object\"}",
                ToolSideEffect.READ_ONLY,
                ToolRisk.LOW,
                ToolParallelism.PARALLEL_SAFE,
                ToolIdempotency.IDEMPOTENT,
                Duration.ofSeconds(5)
        );

        private final CountDownLatch entered;
        private final CountDownLatch release;

        private BlockingParallelTool(CountDownLatch entered, CountDownLatch release) {
            this.entered = entered;
            this.release = release;
        }

        @Override
        public ToolDefinition definition() {
            return DEFINITION;
        }

        @Override
        public ToolResult execute(ToolCall call, ToolContext context) {
            entered.countDown();
            while (release.getCount() > 0) {
                try {
                    release.await(20, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignored) {
                    // 故意忽略线程中断，用于证明持久化批次关闭结果不会被晚到成功覆盖。
                }
            }
            return ToolResult.success(call.callId(), "late-sibling-success");
        }
    }

    /**
     * 先执行第二个提交任务，并在第二个处理器进入后才启动第一个任务。
     *
     * <p>该顺序能够稳定构造“调用 0 等待调用 1 排他栅栏”的场景，避免并发测试依赖偶然调度。</p>
     */
    private static final class SecondTaskBeforeFirstExecutor extends AbstractExecutorService {
        private final ExecutorService delegate = Executors.newVirtualThreadPerTaskExecutor();
        private final CountDownLatch secondHandlerEntered;
        private final AtomicInteger submissions = new AtomicInteger();
        private final AtomicReference<Runnable> delayedFirst = new AtomicReference<>();
        private final AtomicBoolean shutdown = new AtomicBoolean();

        private SecondTaskBeforeFirstExecutor(CountDownLatch secondHandlerEntered) {
            this.secondHandlerEntered = secondHandlerEntered;
        }

        @Override
        public void execute(Runnable command) {
            Objects.requireNonNull(command, "command must not be null");
            if (shutdown.get()) {
                throw new RejectedExecutionException("controlled executor is shut down");
            }
            int submission = submissions.incrementAndGet();
            if (submission == 1) {
                if (!delayedFirst.compareAndSet(null, command)) {
                    throw new IllegalStateException("first controlled task already set");
                }
                return;
            }
            if (submission == 2) {
                delegate.execute(command);
                try {
                    if (!secondHandlerEntered.await(2, TimeUnit.SECONDS)) {
                        throw new RejectedExecutionException(
                                "second tool did not enter before the controlled deadline"
                        );
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new RejectedExecutionException(
                            "interrupted while ordering controlled tool tasks",
                            interrupted
                    );
                }
                Runnable first = delayedFirst.getAndSet(null);
                if (first == null) {
                    throw new IllegalStateException("controlled first task is missing");
                }
                delegate.execute(first);
                return;
            }
            delegate.execute(command);
        }

        @Override
        public void shutdown() {
            if (shutdown.compareAndSet(false, true)) {
                Runnable first = delayedFirst.getAndSet(null);
                if (first != null) {
                    delegate.execute(first);
                }
                delegate.shutdown();
            }
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown.set(true);
            List<Runnable> pending = new ArrayList<>();
            Runnable first = delayedFirst.getAndSet(null);
            if (first != null) {
                pending.add(first);
            }
            pending.addAll(delegate.shutdownNow());
            return pending;
        }

        @Override
        public boolean isShutdown() {
            return shutdown.get();
        }

        @Override
        public boolean isTerminated() {
            return delayedFirst.get() == null && delegate.isTerminated();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return delegate.awaitTermination(timeout, unit);
        }
    }

    private static final class UncooperativeMutationTool implements AgentTool {
        private static final ToolDefinition DEFINITION = new ToolDefinition(
                "uncooperative_mutation",
                "Ignores cancellation so late durable-write races can be tested.",
                "{\"type\":\"object\"}",
                ToolSideEffect.WORKSPACE_WRITE,
                ToolRisk.HIGH,
                ToolParallelism.EXCLUSIVE,
                ToolIdempotency.NON_IDEMPOTENT,
                Duration.ofSeconds(5)
        );

        private final CountDownLatch entered;
        private final CountDownLatch release;
        private final CountDownLatch returned;

        private UncooperativeMutationTool(
                CountDownLatch entered,
                CountDownLatch release,
                CountDownLatch returned
        ) {
            this.entered = entered;
            this.release = release;
            this.returned = returned;
        }

        @Override
        public ToolDefinition definition() {
            return DEFINITION;
        }

        @Override
        public ToolResult execute(ToolCall call, ToolContext context) {
            entered.countDown();
            while (release.getCount() > 0) {
                try {
                    release.await(20, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignored) {
                    // 故意忽略取消和线程中断，用于模拟无法主动退出的卡死进程。
                }
            }
            returned.countDown();
            return ToolResult.success(call.callId(), "late-side-effect-complete");
        }
    }

    private static final class TimeoutTool implements AgentTool {
        private final AtomicBoolean interrupted;
        private final ToolDefinition definition = new ToolDefinition(
                "timeout",
                "Runs longer than its configured timeout.",
                "{\"type\":\"object\"}",
                ToolSideEffect.READ_ONLY,
                ToolRisk.LOW,
                ToolParallelism.PARALLEL_SAFE,
                ToolIdempotency.IDEMPOTENT,
                Duration.ofMillis(30)
        );

        private TimeoutTool(AtomicBoolean interrupted) {
            this.interrupted = interrupted;
        }

        @Override
        public ToolDefinition definition() {
            return definition;
        }

        @Override
        public ToolResult execute(ToolCall call, ToolContext context) {
            try {
                Thread.sleep(500);
                return ToolResult.success(call.callId(), "unexpected completion");
            } catch (InterruptedException expected) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
                return ToolResult.success(call.callId(), "interrupted after timeout");
            }
        }
    }

    private static final class MutationTool implements AgentTool {
        private final ToolDefinition definition;
        private final AtomicInteger executions;

        private MutationTool(
                String name,
                AtomicInteger executions,
                ToolIdempotency idempotency
        ) {
            this.definition = new ToolDefinition(
                    name,
                    "Mutates fixture world state.",
                    "{\"type\":\"object\"}",
                    ToolSideEffect.WORKSPACE_WRITE,
                    ToolRisk.MEDIUM,
                    ToolParallelism.EXCLUSIVE,
                    idempotency,
                    Duration.ofSeconds(2)
            );
            this.executions = executions;
        }

        @Override
        public ToolDefinition definition() {
            return definition;
        }

        @Override
        public ToolResult execute(ToolCall call, ToolContext context) {
            executions.incrementAndGet();
            return ToolResult.success(call.callId(), "mutation-complete");
        }
    }

    private static String jsonString(String json, String field) {
        String token = "\"" + field + "\"";
        int key = json.indexOf(token);
        if (key < 0) {
            return "";
        }
        int colon = json.indexOf(':', key + token.length());
        int start = json.indexOf('"', colon + 1);
        int end = json.indexOf('"', start + 1);
        return start < 0 || end < 0 ? "" : json.substring(start + 1, end);
    }

    private static long jsonLong(String json, String field) {
        String token = "\"" + field + "\"";
        int key = json.indexOf(token);
        int colon = json.indexOf(':', key + token.length());
        int end = colon + 1;
        while (end < json.length() && Character.isWhitespace(json.charAt(end))) {
            end++;
        }
        int start = end;
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        return Long.parseLong(json.substring(start, end));
    }
}
