package dev.infinityagent.model.stream;

import dev.infinityagent.model.output.ModelOutput;

import java.util.List;
import java.util.Objects;

/**
 * 表示供应商已经完整结束一个模型输出项。
 *
 * <p>该事件对应 Codex 的 {@code ResponseEvent::OutputItemDone} 语义，是工具调用可以成立的
 * 最早边界。Infinity 当前仍在 sampling 终态后把同一响应的完成项原子写入 MySQL，再派发
 * 工具；这是跨供应商和崩溃恢复的一致性适配，不会把此事件降级成普通 UI 增量。</p>
 *
 * @param context 模型流上下文
 * @param sequence 当前模型尝试内的事件序号
 * @param outputIndex 当前响应内稳定的输出项序号
 * @param providerItemId 供应商输出项标识；兼容协议缺失时由适配器生成稳定标识
 * @param outputs 一个供应商输出项转换得到的 Provider 无关完整输出；Message 可能包含多个内容分区
 */
public record ModelOutputItemCompleted(
        ModelStreamContext context,
        long sequence,
        long outputIndex,
        String providerItemId,
        List<ModelOutput> outputs
) implements ModelResponseEvent {
    /** 校验完整输出项的上下文、序号、稳定标识和正文对象。 */
    public ModelOutputItemCompleted {
        Objects.requireNonNull(context, "context 不能为空");
        if (sequence < 0 || outputIndex < 0) {
            throw new IllegalArgumentException("sequence 和 outputIndex 不能为负数");
        }
        providerItemId = requireText(providerItemId, "providerItemId");
        outputs = List.copyOf(Objects.requireNonNull(outputs, "outputs 不能为空"));
        if (outputs.isEmpty()) {
            throw new IllegalArgumentException("完整输出项不能为空");
        }
    }

    /** 校验并返回非空白文本。 */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return value;
    }
}
