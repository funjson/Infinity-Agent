package dev.infinityagent.model.openai.error;

import com.openai.errors.OpenAIInvalidDataException;
import com.openai.errors.OpenAIServiceException;
import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 把 OpenAI Java SDK 异常转换为 Runtime 可理解的稳定错误分类。
 */
public final class OpenAiErrorMapper {

    /**
     * 禁止实例化只提供静态转换能力的错误映射器。
     */
    private OpenAiErrorMapper() {
    }

    /**
     * 转换供应商调用异常，并避免把响应正文或访问凭证写入模型异常消息。
     *
     * @param failure SDK 或协议处理异常
     * @return Runtime 标准模型异常
     */
    public static ModelException map(RuntimeException failure) {
        Objects.requireNonNull(failure, "failure 不能为空");
        if (failure instanceof CancellationRequestedException cancellation) {
            // 取消异常用于驱动 Agent Task 退出，不属于模型供应商错误。
            // 即使未来调用方调整捕获边界，也不能把取消误分类成可重试传输故障。
            throw cancellation;
        }
        if (failure instanceof ModelException modelException) {
            return modelException;
        }
        if (failure instanceof OpenAIInvalidDataException) {
            return new ModelException(
                    ModelErrorKind.FATAL,
                    "供应商响应不符合 SDK 数据契约",
                    failure
            );
        }
        if (failure instanceof OpenAIServiceException serviceFailure) {
            return mapServiceFailure(serviceFailure);
        }
        return new ModelException(
                ModelErrorKind.RETRYABLE_TRANSPORT,
                "模型供应商连接失败",
                failure
        );
    }

    /**
     * 根据 HTTP 状态码和安全摘要映射供应商服务异常。
     */
    private static ModelException mapServiceFailure(OpenAIServiceException failure) {
        int statusCode = failure.statusCode();
        Duration retryAfter = retryAfter(failure.headers().values("retry-after"));
        if (statusCode == 429) {
            return new ModelException(
                    ModelErrorKind.RATE_LIMIT,
                    "模型供应商触发速率限制",
                    failure,
                    retryAfter
            );
        }
        if (statusCode == 408 || statusCode == 409 || statusCode >= 500) {
            return new ModelException(
                    ModelErrorKind.RETRYABLE_TRANSPORT,
                    "模型供应商暂时不可用，状态码=" + statusCode,
                    failure,
                    retryAfter
            );
        }
        if (statusCode == 401 || statusCode == 403) {
            return new ModelException(
                    ModelErrorKind.AUTHENTICATION,
                    "模型供应商认证或权限校验失败，状态码=" + statusCode,
                    failure
            );
        }
        if (statusCode == 404) {
            return new ModelException(
                    ModelErrorKind.UNSUPPORTED_CAPABILITY,
                    "模型供应商不支持当前接口或模型，状态码=404",
                    failure
            );
        }
        if (isContextWindowFailure(failure)) {
            return new ModelException(
                    ModelErrorKind.CONTEXT_WINDOW_EXCEEDED,
                    "模型上下文窗口已超限",
                    failure
            );
        }
        return new ModelException(
                ModelErrorKind.INVALID_REQUEST,
                "模型供应商拒绝请求，状态码=" + statusCode,
                failure
        );
    }

    /**
     * 从供应商安全错误字段中识别上下文窗口超限。
     */
    private static boolean isContextWindowFailure(OpenAIServiceException failure) {
        String code = failure.code().orElse("").toLowerCase(Locale.ROOT);
        String type = failure.type().orElse("").toLowerCase(Locale.ROOT);
        return code.contains("context") || type.contains("context");
    }

    /**
     * 解析标准 Retry-After 秒数；无法解析时返回空值。
     */
    private static Duration retryAfter(List<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        try {
            long seconds = Long.parseLong(values.getFirst().trim());
            return seconds < 0 ? null : Duration.ofSeconds(seconds);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
