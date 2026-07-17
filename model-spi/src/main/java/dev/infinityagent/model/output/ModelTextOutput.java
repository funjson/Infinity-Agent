package dev.infinityagent.model.output;

import java.util.Objects;

/**
 * 表示模型返回的普通文本输出。
 */
public record ModelTextOutput(String text) implements ModelOutput {
    /**
     * 校验模型文本输出，确保输出项始终包含可持久化正文。
     */
    public ModelTextOutput {
        Objects.requireNonNull(text, "text must not be null");
    }
}
