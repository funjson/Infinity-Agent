package dev.infinityagent.runtime.harness;

import java.util.Objects;

/**
 * 表示 SessionTask 正常结束后返回给 Harness 的结果。
 */
public record SessionTaskResult(String finalText) {
    /**
     * 规范化任务最终文本；空值转换为空字符串，避免终态处理出现空指针。
     */
    public SessionTaskResult {
        finalText = Objects.requireNonNullElse(finalText, "");
    }
}
