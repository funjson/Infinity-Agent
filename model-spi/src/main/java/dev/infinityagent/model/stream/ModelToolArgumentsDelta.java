package dev.infinityagent.model.stream;

import java.util.Objects;

/**
 * 表示一个已识别 Function Tool Call 的参数 JSON 增量。
 *
 * <p>Call ID 和工具名必须在事件发布前已经确定。若兼容供应商先发送参数、后发送
 * 标识，协议适配器需要暂存增量，不能发布无法关联的事件。</p>
 *
 * @param context 模型流上下文
 * @param sequence 当前模型尝试内的事件序号
 * @param outputIndex 协议内工具分区序号；Responses 使用 response.output_index，Chat 使用 tool_call.index；
 *                    Chat 值不能与流结束后合成的完成项索引关联
 * @param callId 工具调用标识
 * @param toolName 工具名称
 * @param delta 参数 JSON 增量
 */
public record ModelToolArgumentsDelta(
        ModelStreamContext context,
        long sequence,
        long outputIndex,
        String callId,
        String toolName,
        String delta
) implements ModelStreamEvent {
    /**
     * 校验工具参数增量和稳定调用标识。
     */
    public ModelToolArgumentsDelta {
        Objects.requireNonNull(context, "context must not be null");
        if (sequence < 0 || outputIndex < 0) {
            throw new IllegalArgumentException("sequence and outputIndex must be non-negative");
        }
        callId = requireText(callId, "callId");
        toolName = requireText(toolName, "toolName");
        Objects.requireNonNull(delta, "delta must not be null");
        if (delta.isEmpty()) {
            throw new IllegalArgumentException("delta must not be empty");
        }
    }

    /**
     * 校验不可为空白的工具标识文本。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
