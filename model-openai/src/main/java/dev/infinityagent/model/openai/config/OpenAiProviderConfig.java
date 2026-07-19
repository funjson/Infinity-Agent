package dev.infinityagent.model.openai.config;

import dev.infinityagent.model.protocol.ModelProtocol;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;

/**
 * 描述一个使用 OpenAI 兼容协议的模型供应商连接配置。
 *
 * <p>该类型刻意覆盖 {@link #toString()}，防止 API Key 通过异常、调试器或结构化日志泄露。</p>
 */
public final class OpenAiProviderConfig {
    private final String providerId;
    private final ModelProtocol protocol;
    private final String baseUrl;
    private final String apiKey;
    private final Duration timeout;

    /**
     * 创建并校验供应商连接配置。
     *
     * @param providerId Runtime 使用的供应商标识
     * @param protocol 供应商支持的 OpenAI 兼容协议
     * @param baseUrl 请求基础地址
     * @param apiKey 供应商访问凭证
     * @param timeout 单次模型请求超时
     */
    public OpenAiProviderConfig(
            String providerId,
            ModelProtocol protocol,
            String baseUrl,
            String apiKey,
            Duration timeout
    ) {
        this.providerId = requireText(providerId, "providerId");
        this.protocol = Objects.requireNonNull(protocol, "protocol 不能为空");
        if (protocol == ModelProtocol.FAKE) {
            throw new IllegalArgumentException("OpenAI 适配器不能使用 FAKE 协议");
        }
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.apiKey = requireText(apiKey, "apiKey");
        this.timeout = requirePositive(timeout, "timeout");
    }

    /**
     * 返回 Runtime 用于路由请求的供应商标识。
     *
     * @return 供应商标识
     */
    public String providerId() {
        return providerId;
    }

    /**
     * 返回该供应商使用的线协议。
     *
     * @return 模型协议
     */
    public ModelProtocol protocol() {
        return protocol;
    }

    /**
     * 返回已经去除末尾斜杠的请求基础地址。
     *
     * @return 基础地址
     */
    public String baseUrl() {
        return baseUrl;
    }

    /**
     * 返回供应商访问凭证。
     *
     * <p>调用方只能把该值传入 SDK 客户端，禁止写入日志、事件或持久化会话。</p>
     *
     * @return API Key
     */
    public String apiKey() {
        return apiKey;
    }

    /**
     * 返回单次模型请求超时。
     *
     * @return 请求超时
     */
    public Duration timeout() {
        return timeout;
    }

    /**
     * 计算不含 API Key 的供应商路由指纹。
     *
     * <p>Codex 的 Turn Context 同时冻结 ModelInfo 和 Model Provider。Infinity 在跨进程恢复时
     * 不能持久化凭证，因此仅把影响调用语义的协议、规范化端点和超时纳入指纹。
     * 如果这些值在任务恢复前发生变化，Runtime 将在发出模型请求前拒绝续跑。</p>
     *
     * @return 供应商路由 SHA-256 指纹
     */
    public String routeFingerprint() {
        String source = String.join("\n", providerId, protocol.name(), baseUrl, timeout.toString());
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            // SHA-256 是 JDK 必须提供的算法；若运行环境缺失，则不能安全恢复 Turn。
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", impossible);
        }
    }

    /**
     * 返回不包含凭证的安全调试文本。
     *
     * @return 脱敏后的配置说明
     */
    @Override
    public String toString() {
        return "OpenAiProviderConfig[providerId=" + providerId
                + ", protocol=" + protocol
                + ", routeFingerprint=" + routeFingerprint()
                + ", apiKey=***"
                + ", timeout=" + timeout + "]";
    }

    /**
     * 校验并规范化供应商基础地址。
     */
    private static String normalizeBaseUrl(String value) {
        String normalized = requireText(value, "baseUrl");
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /**
     * 校验文本字段非空，并返回去除首尾空白后的值。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }

    /**
     * 校验持续时间严格大于零。
     */
    private static Duration requirePositive(Duration value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(field + " 必须大于零");
        }
        return value;
    }
}
