package dev.infinityagent.model.exception;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * 表示模型适配器向 Runtime 暴露的标准化异常。
 */
public final class ModelException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final ModelErrorKind kind;
    private final Duration retryAfter;
    /**
     * 创建不包含底层原因和建议重试时间的模型异常。
     */
    public ModelException(ModelErrorKind kind, String message) {
        this(kind, message, null, null);
    }
    /**
     * 创建包含底层原因但不包含建议重试时间的模型异常。
     */
    public ModelException(ModelErrorKind kind, String message, Throwable cause) {
        this(kind, message, cause, null);
    }
    /**
     * 创建包含异常分类、底层原因和供应商建议重试时间的完整模型异常。
     */
    public ModelException(
            ModelErrorKind kind,
            String message,
            Throwable cause,
            Duration retryAfter
    ) {
        super(message, cause);
        this.kind = Objects.requireNonNull(kind, "kind must not be null");
        this.retryAfter = retryAfter;
    }
    /**
     * 返回稳定的类型或错误分类。
     */
    public ModelErrorKind kind() {
        return kind;
    }
    /**
     * 返回供应商建议的重试等待时间；供应商未提供时返回空结果。
     */
    public Optional<Duration> retryAfter() {
        return Optional.ofNullable(retryAfter);
    }
    /**
     * 判断该模型异常是否允许 Runtime 自动重试。
     */
    public boolean retryable() {
        return kind == ModelErrorKind.RETRYABLE_TRANSPORT || kind == ModelErrorKind.RATE_LIMIT;
    }
}
