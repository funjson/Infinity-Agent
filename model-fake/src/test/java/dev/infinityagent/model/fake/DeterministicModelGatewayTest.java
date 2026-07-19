package dev.infinityagent.model.fake;


import dev.infinityagent.model.fake.gateway.DeterministicModelGateway;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.protocol.ModelProtocol;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.model.message.ModelMessage;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.model.request.ModelToolDefinition;
import dev.infinityagent.model.message.ToolResultMessage;
import dev.infinityagent.model.message.UserModelMessage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class DeterministicModelGatewayTest {
    private final DeterministicModelGateway gateway = new DeterministicModelGateway();

    @Test
    void requestsEchoOnTheFirstStep() {
        var step = gateway.generate(
                request(List.of(new UserModelMessage("hello"))),
                CancellationSignal.NONE
        );

        assertEquals(ModelStopReason.TOOL_CALLS, step.stopReason());
        assertInstanceOf(ModelToolCallOutput.class, step.outputs().getFirst());
    }

    @Test
    void completesAfterReceivingToolResult() {
        var step = gateway.generate(
                request(List.of(
                        new UserModelMessage("hello"),
                        new ToolResultMessage("call-1", "echo", true, "hello")
                )),
                CancellationSignal.NONE
        );

        assertEquals(ModelStopReason.FINAL, step.stopReason());
    }

    private static ModelRequest request(List<ModelMessage> messages) {
        ModelRef modelRef = new ModelRef("fake", "deterministic-v1");
        ModelInfo modelInfo = new ModelInfo(
                modelRef, ModelProtocol.FAKE, ModelCapabilities.compatibleDefault(),
                "测试基础指令", "default-v1", "default-route-v1"
        );
        return new ModelRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                1,
                1,
                "a".repeat(64),
                modelRef,
                modelInfo,
                modelInfo.baseInstructions(),
                messages,
                List.of(new ModelToolDefinition("echo", "echo", "{}")),
                1024
        );
    }
}
