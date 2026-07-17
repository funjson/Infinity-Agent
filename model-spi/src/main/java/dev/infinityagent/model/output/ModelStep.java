package dev.infinityagent.model.output;

import java.util.List;
import java.util.Objects;

/**
 * 封装一次模型采样的输出项、停止原因和 Token 用量。
 */
public record ModelStep(
        List<ModelOutput> outputs,
        ModelStopReason stopReason,
        ModelUsage usage
) {
    /**
     * 校验一次模型采样的输出集合、停止原因和令牌用量，并复制集合防止外部修改。
     */
    public ModelStep {
        outputs = List.copyOf(Objects.requireNonNull(outputs, "outputs must not be null"));
        Objects.requireNonNull(stopReason, "stopReason must not be null");
        Objects.requireNonNull(usage, "usage must not be null");
    }
}
