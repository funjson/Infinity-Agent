package dev.infinityagent.runtime.exception;

import java.util.UUID;

/**
 * 表示恢复任务时当前 ModelInfo 或协议配置与 Turn 创建时不一致。
 *
 * <p>Infinity 持久化无凭证模型执行契约，并在恢复或采样前校验当前节点兼容性。
 * 配置漂移必须由兼容节点接管或创建新 Turn，不能用新能力继续旧任务。</p>
 */
public final class ModelConfigurationDriftException extends IllegalStateException {
    private static final long serialVersionUID = 1L;
    private final ModelConfigurationDriftKind driftKind;

    /**
     * 创建带稳定错误码和任务标识的配置漂移异常。
     *
     * @param taskId 发生漂移的任务标识
     */
    public ModelConfigurationDriftException(
            UUID taskId,
            ModelConfigurationDriftKind driftKind
    ) {
        super("MODEL_CONFIGURATION_DRIFT: task=" + taskId + ", reason=" + driftKind);
        this.driftKind = java.util.Objects.requireNonNull(driftKind, "driftKind 不能为空");
    }

    /**
     * 返回不包含端点、凭证或供应商响应的稳定漂移原因。
     *
     * @return 模型配置漂移分类
     */
    public ModelConfigurationDriftKind driftKind() {
        return driftKind;
    }
}
