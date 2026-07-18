package dev.infinityagent.model.openai.client;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.model.openai.config.OpenAiProviderConfig;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按供应商复用官方 OpenAI Java SDK 客户端及其连接池。
 *
 * <p>SDK 客户端是长生命周期对象。每次采样都新建客户端会重复创建连接池和线程池，
 * 因此该工厂按供应商标识缓存客户端，并在 Spring 容器关闭时统一释放。</p>
 */
public final class OpenAiClientFactory implements AutoCloseable {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(OpenAiClientFactory.class);

    private final Map<String, ClientHolder> clients = new ConcurrentHashMap<>();

    /**
     * 返回供应商对应的共享 SDK 客户端。
     *
     * @param config 供应商配置
     * @return 可复用客户端
     */
    public OpenAIClient getOrCreate(OpenAiProviderConfig config) {
        Objects.requireNonNull(config, "config 不能为空");
        ClientHolder holder = clients.compute(config.providerId(), (providerId, existing) -> {
            if (existing != null) {
                existing.requireCompatible(config);
                return existing;
            }
            return new ClientHolder(config, createClient(config));
        });
        return holder.client();
    }

    /**
     * 关闭全部已创建客户端，并清空缓存。
     */
    @Override
    public void close() {
        clients.forEach((providerId, holder) -> {
            try {
                holder.client().close();
            } catch (RuntimeException failure) {
                // 关闭阶段不再向上抛出，避免单个客户端阻断其他连接池释放。
                LOGGER.warn("infinity.agent.model.client.close_failed", null, null, null,
                        "providerId=" + providerId + " errorType=" + failure.getClass().getSimpleName());
            }
        });
        clients.clear();
    }

    /**
     * 按配置创建关闭 SDK 自动重试的客户端。
     *
     * <p>Infinity Agent Runtime 已经统一实现重试和退避。这里把 SDK 重试次数设为零，
     * 避免两层重试相乘后放大成本和延迟。</p>
     */
    private static OpenAIClient createClient(OpenAiProviderConfig config) {
        return OpenAIOkHttpClient.builder()
                .baseUrl(config.baseUrl())
                .apiKey(config.apiKey())
                .timeout(config.timeout())
                .maxRetries(0)
                .build();
    }

    /**
     * 保存客户端创建时使用的非敏感连接参数，用于阻止同一供应商标识漂移。
     */
    private record ClientHolder(
            String baseUrl,
            String protocol,
            OpenAIClient client
    ) {
        /**
         * 从供应商配置和客户端创建缓存项。
         */
        private ClientHolder(OpenAiProviderConfig config, OpenAIClient client) {
            this(config.baseUrl(), config.protocol().name(), client);
        }

        /**
         * 校验重复使用同一供应商标识时基础地址和协议没有发生漂移。
         */
        private void requireCompatible(OpenAiProviderConfig config) {
            if (!baseUrl.equals(config.baseUrl()) || !protocol.equals(config.protocol().name())) {
                throw new IllegalStateException(
                        "供应商 " + config.providerId() + " 的客户端配置在运行期间发生漂移"
                );
            }
        }
    }
}
