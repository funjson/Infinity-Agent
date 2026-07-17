package dev.infinityagent.model.fake.gateway;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelTextOutput;
import dev.infinityagent.model.output.ModelToolCallOutput;
import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.message.ToolResultMessage;
import dev.infinityagent.model.message.UserModelMessage;

import java.util.List;

/**
 * 提供固定两步行为的无网络模型实现，用于基础闭环验收。
 */
public final class DeterministicModelGateway implements ModelGateway {
    /**
     * 调用模型实现并返回一次标准化采样结果。
     */
    @Override
    public ModelStep generate(ModelRequest request, CancellationSignal cancellationSignal) {
        cancellationSignal.throwIfCancellationRequested();
        ToolResultMessage lastToolResult = request.messages().stream()
                .filter(ToolResultMessage.class::isInstance)
                .map(ToolResultMessage.class::cast)
                .reduce((first, second) -> second)
                .orElse(null);

        if (lastToolResult != null) {
            return new ModelStep(
                    List.of(new ModelTextOutput(
                            "deterministic-complete: " + lastToolResult.output()
                    )),
                    ModelStopReason.FINAL,
                    ModelUsage.unknown()
            );
        }

        String text = request.messages().stream()
                .filter(UserModelMessage.class::isInstance)
                .map(UserModelMessage.class::cast)
                .map(UserModelMessage::content)
                .reduce((first, second) -> second)
                .orElse("");

        boolean echoAvailable = request.tools().stream().anyMatch(tool -> tool.name().equals("echo"));
        if (!echoAvailable) {
            return new ModelStep(
                    List.of(new ModelTextOutput("deterministic-complete: " + text)),
                    ModelStopReason.FINAL,
                    ModelUsage.unknown()
            );
        }

        return new ModelStep(
                List.of(new ModelToolCallOutput(
                        "fake-echo-1",
                        "echo",
                        "{\"text\":\"" + escape(text) + "\"}"
                )),
                ModelStopReason.TOOL_CALLS,
                ModelUsage.unknown()
        );
    }

    /**
     * 转义 JSON 字符串中的反斜杠、引号、换行和控制字符。
     */
    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
