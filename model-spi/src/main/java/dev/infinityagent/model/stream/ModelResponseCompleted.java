package dev.infinityagent.model.stream;

import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelUsage;

import java.util.Objects;

/**
 * 表示供应商已经正常结束当前模型 sampling。
 *
 * <p>该事件只结束一次模型请求，不直接完成 Turn 或 Task。存在工具调用时，Harness 仍需
 * 等待工具结果并继续下一次 sampling。</p>
 *
 * @param context 模型流上下文
 * @param sequence 当前模型尝试内的终态序号
 * @param stopReason 正常停止原因，只允许 FINAL 或 TOOL_CALLS
 * @param usage 完整响应的 Token 用量
 */
public record ModelResponseCompleted(
        ModelStreamContext context,
        long sequence,
        ModelStopReason stopReason,
        ModelUsage usage
) implements ModelResponseEvent {
    /** 校验正常 sampling 终态。 */
    public ModelResponseCompleted {
        Objects.requireNonNull(context, "context 不能为空");
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence 不能为负数");
        }
        Objects.requireNonNull(stopReason, "stopReason 不能为空");
        if (stopReason != ModelStopReason.FINAL && stopReason != ModelStopReason.TOOL_CALLS) {
            throw new IllegalArgumentException("正常终态只允许 FINAL 或 TOOL_CALLS");
        }
        Objects.requireNonNull(usage, "usage 不能为空");
    }
}
