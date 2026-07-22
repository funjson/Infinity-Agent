package dev.infinityagent.model.stream;

import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.output.ModelOutput;
import dev.infinityagent.model.output.ModelToolCallOutput;

import java.util.List;
import java.util.Objects;

/**
 * 表示供应商以输出预算耗尽或明确失败结束当前 sampling。
 *
 * <p>Codex Responses Runtime 把 failed/incomplete 作为错误；Infinity 为统一多供应商停止
 * 语义，保留已完成的安全非工具项，并由 Harness 原子失败收口。该事件不能触发模型传输
 * 自动重试，也不能把任何半截工具参数交给 Tool Harness。{@code retainedOutputs} 是供应商
 * 最终状态裁决后的权威保留集合，会替代流中先前完成项的临时聚合结果。</p>
 *
 * @param context 模型流上下文
 * @param sequence 当前模型尝试内的终态序号
 * @param stopReason 只允许 MAX_OUTPUT 或 FAILED
 * @param usage 已返回的 Token 用量
 * @param retainedOutputs 供应商最终状态确认可保留的完整非工具输出
 */
public record ModelResponseTerminated(
        ModelStreamContext context,
        long sequence,
        ModelStopReason stopReason,
        ModelUsage usage,
        List<ModelOutput> retainedOutputs
) implements ModelResponseEvent {
    /** 校验非正常 sampling 终态。 */
    public ModelResponseTerminated {
        Objects.requireNonNull(context, "context 不能为空");
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence 不能为负数");
        }
        Objects.requireNonNull(stopReason, "stopReason 不能为空");
        if (stopReason != ModelStopReason.MAX_OUTPUT && stopReason != ModelStopReason.FAILED) {
            throw new IllegalArgumentException("非正常终态只允许 MAX_OUTPUT 或 FAILED");
        }
        Objects.requireNonNull(usage, "usage 不能为空");
        retainedOutputs = List.copyOf(Objects.requireNonNull(
                retainedOutputs,
                "retainedOutputs 不能为空"
        ));
        if (retainedOutputs.stream().anyMatch(ModelToolCallOutput.class::isInstance)) {
            throw new IllegalArgumentException("非正常终态不能保留可执行工具调用");
        }
    }
}
