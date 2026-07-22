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
    private final boolean streaming;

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
        this(providerId, protocol, baseUrl, apiKey, timeout, false);
    }

    /**
     * 创建并校验包含流式传输开关的供应商连接配置。
     *
     * <p>保留五参数构造器是为了兼容已有同步测试和显式同步调用。控制面生产配置会明确
     * 传入该开关，避免升级后悄然改变现有供应商的线协议行为。</p>
     *
     * @param providerId Runtime 使用的供应商标识
     * @param protocol 供应商支持的 OpenAI 兼容协议
     * @param baseUrl 请求基础地址
     * @param apiKey 供应商访问凭证
     * @param timeout 单次模型请求超时
     * @param streaming 是否使用供应商流式端点
     */
    public OpenAiProviderConfig(
            String providerId,
            ModelProtocol protocol,
            String baseUrl,
            String apiKey,
            Duration timeout,
            boolean streaming
    ) {
        this.providerId = requireText(providerId, "providerId");
        this.protocol = Objects.requireNonNull(protocol, "protocol 不能为空");
        if (protocol == ModelProtocol.FAKE) {
            throw new IllegalArgumentException("OpenAI 适配器不能使用 FAKE 协议");
        }
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.apiKey = requireText(apiKey, "apiKey");
        this.timeout = requirePositive(timeout, "timeout");
        this.streaming = streaming;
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
     * 判断当前连接是否使用流式模型端点。
     *
     * @return 使用流式传输时为 {@code true}
     */
    public boolean streaming() {
        return streaming;
    }

    /**
     * 计算不含 API Key 的供应商路由指纹。
     *
     * <p>Codex 的 Turn Context 同时冻结 ModelInfo 和 Model Provider。Infinity 在跨进程恢复时
     * 不能持久化凭证，因此仅把影响调用语义的协议、规范化端点、超时和流式开关纳入指纹。
     * 如果这些值在任务恢复前发生变化，Runtime 将在发出模型请求前拒绝续跑。</p>
     *
     * @return 供应商路由 SHA-256 指纹
     */
    public String routeFingerprint() {
        String source = String.join(
                "\n",
                providerId,
                protocol.name(),
                baseUrl,
                timeout.toString(),
                Boolean.toString(streaming)
        );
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
                + ", timeout=" + timeout
                + ", streaming=" + streaming + "]";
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
