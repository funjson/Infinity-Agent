package dev.infinityagent.runtime.exception;

import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.runtime.store.ItemWrite;
import dev.infinityagent.runtime.store.TranscriptWrite;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示供应商已经返回响应，但响应没有形成可继续执行的完整采样结果。
 *
 * <p>该异常与传输失败不同：已完成的文本和 Provider State 会先由 Runtime 原子持久化，
 * 随后异常仅负责把稳定失败原因交给 Harness 收口 Task、Turn 与 Thread。模型输出达到上限
 * 或供应商明确报告失败时，Runtime 不会自动重新采样，也不会执行同一响应里的工具调用。</p>
 */
public final class ModelResponseTerminatedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final ModelStopReason stopReason;
    private final UUID stepId;
    private final transient List<TranscriptWrite> transcripts;
    private final transient List<ItemWrite> items;
    private final Instant terminatedAt;

    /**
     * 使用 Provider 无关停止原因创建稳定的 Runtime 失败。
     *
     * @param stopReason 仅允许 {@link ModelStopReason#MAX_OUTPUT} 或
     *                   {@link ModelStopReason#FAILED}
     * @param stepId 当前模型步骤标识
     * @param transcripts 已完成的文本和 Provider State
     * @param items 已完成的客户端观察事件
     * @param terminatedAt 供应商终止响应的处理时间
     */
    public ModelResponseTerminatedException(
            ModelStopReason stopReason,
            UUID stepId,
            List<TranscriptWrite> transcripts,
            List<ItemWrite> items,
            Instant terminatedAt
    ) {
        super(safeMessage(stopReason));
        this.stopReason = requireFailureReason(stopReason);
        this.stepId = Objects.requireNonNull(stepId, "stepId 不能为空");
        this.transcripts = List.copyOf(Objects.requireNonNull(transcripts, "transcripts 不能为空"));
        this.items = List.copyOf(Objects.requireNonNull(items, "items 不能为空"));
        this.terminatedAt = Objects.requireNonNull(terminatedAt, "terminatedAt 不能为空");
    }

    /**
     * 返回供应商无关的响应停止原因。
     *
     * @return 模型响应停止原因
     */
    public ModelStopReason stopReason() {
        return stopReason;
    }

    /** 返回需要与失败聚合一起关闭的模型步骤标识。 */
    public UUID stepId() {
        return stepId;
    }

    /** 返回已完成且允许进入 Transcript 的模型输出。 */
    public List<TranscriptWrite> transcripts() {
        return transcripts;
    }

    /** 返回已完成且允许向客户端公开的观察事件。 */
    public List<ItemWrite> items() {
        return items;
    }

    /** 返回模型响应终止的统一处理时间。 */
    public Instant terminatedAt() {
        return terminatedAt;
    }

    /**
     * 返回控制面、事件和日志共同使用的稳定错误码。
     *
     * @return 不包含供应商正文的稳定错误码
     */
    public String errorCode() {
        return switch (stopReason) {
            case MAX_OUTPUT -> "MODEL_MAX_OUTPUT_REACHED";
            case FAILED -> "MODEL_RESPONSE_FAILED";
            default -> throw new IllegalStateException("非失败停止原因不能映射错误码：" + stopReason);
        };
    }

    /**
     * 返回可写入错误事件的中文安全说明。
     *
     * @return 不包含模型正文或供应商响应的安全说明
     */
    public String safeMessage() {
        return safeMessage(stopReason);
    }

    /** 校验停止原因属于 Runtime 失败分支。 */
    private static ModelStopReason requireFailureReason(ModelStopReason stopReason) {
        Objects.requireNonNull(stopReason, "stopReason 不能为空");
        if (stopReason != ModelStopReason.MAX_OUTPUT && stopReason != ModelStopReason.FAILED) {
            throw new IllegalArgumentException("仅 MAX_OUTPUT 或 FAILED 可以终结模型响应");
        }
        return stopReason;
    }

    /** 根据停止原因生成不泄露响应正文的中文说明。 */
    private static String safeMessage(ModelStopReason stopReason) {
        ModelStopReason checked = requireFailureReason(stopReason);
        return switch (checked) {
            case MAX_OUTPUT -> "模型输出达到上限，当前响应未完整结束";
            case FAILED -> "模型供应商报告当前响应失败";
            default -> throw new IllegalStateException("非失败停止原因不能生成失败说明：" + checked);
        };
    }
}
