package dev.infinityagent.runtime.api;


import dev.infinityagent.runtime.config.AgentHarnessConfig;
import dev.infinityagent.runtime.harness.AgentHarness;
import dev.infinityagent.runtime.harness.RegularSessionTask;
import dev.infinityagent.runtime.model.ModelInvocationRuntime;
import dev.infinityagent.runtime.scheduler.AgentTaskScheduler;
import dev.infinityagent.runtime.step.StepContextFactory;
import dev.infinityagent.runtime.step.WorldStateProvider;
import dev.infinityagent.runtime.store.InMemoryAgentStateStore;
import dev.infinityagent.runtime.support.Sleeper;
import dev.infinityagent.runtime.tool.ToolCallRuntime;
import dev.infinityagent.runtime.tool.ToolRegistry;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.thread.ThreadStatus;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelTextOutput;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.message.ToolResultMessage;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class AgentRuntimeTest {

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

    private static final class Fixture implements AutoCloseable {
        private final InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        private final Clock clock = Clock.systemUTC();
        private final ExecutorService toolExecutor = Executors.newVirtualThreadPerTaskExecutor();
        private final AgentTaskScheduler scheduler;
        private final AgentRuntime runtime;

        private Fixture(ModelGateway model, List<? extends AgentTool> tools, int maxSteps) {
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
            WorldStateProvider worldState = WorldStateProvider.fixed("test-workspace");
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
                    store, worldState, toolExecutor, clock
            );
            AgentHarness harness = new AgentHarness(
                    store,
                    stepFactory,
                    modelRuntime,
                    toolRuntime,
                    clock,
                    List.of(new RegularSessionTask())
            );
            scheduler = new AgentTaskScheduler(store, harness, clock, config);
            runtime = new AgentRuntime(store, scheduler, worldState, config, clock);
        }

        private UUID createThread() {
            UUID threadId = UUID.randomUUID();
            store.createThread(threadId, new ModelRef("fake", "test"), clock.instant());
            return threadId;
        }

        @Override
        public void close() {
            runtime.close();
            toolExecutor.shutdownNow();
        }
    }
}
