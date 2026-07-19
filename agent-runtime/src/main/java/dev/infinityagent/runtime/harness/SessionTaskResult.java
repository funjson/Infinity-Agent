package dev.infinityagent.runtime.harness;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示 SessionTask 已持久化最终响应检查点后返回给 Harness 的结果。
 *
 * @param finalStepId 已进入 {@code FINAL_READY} 的最终采样步骤标识
 * @param finalText 已持久化的最终模型文本
 */
public record SessionTaskResult(UUID finalStepId, String finalText) {
    /**
     * 校验最终步骤标识并规范化最终文本；空值转换为空字符串。
     */
    public SessionTaskResult {
        Objects.requireNonNull(finalStepId, "最终步骤标识不能为空");
        finalText = Objects.requireNonNullElse(finalText, "");
    }
}
