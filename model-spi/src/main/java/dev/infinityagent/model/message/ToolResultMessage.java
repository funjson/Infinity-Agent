package dev.infinityagent.model.message;

import java.util.Objects;

/**
 * 表示回传给模型的工具执行结果。
 */
public record ToolResultMessage(
        String callId,
        String toolName,
        boolean success,
        String output
) implements ModelMessage {
    /**
     * 校验工具结果消息的调用标识、工具名称和模型可见输出。
     */
    public ToolResultMessage {
        Objects.requireNonNull(callId, "callId must not be null");
        Objects.requireNonNull(toolName, "toolName must not be null");
        Objects.requireNonNull(output, "output must not be null");
    }
    /**
     * 返回工具角色，使执行结果能够与原工具调用正确关联。
     */
    @Override
    public ModelRole role() {
        return ModelRole.TOOL;
    }
}
