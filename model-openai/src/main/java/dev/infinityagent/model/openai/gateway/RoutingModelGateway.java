package dev.infinityagent.model.openai.gateway;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.request.ModelRequest;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 根据模型请求中的供应商标识选择具体协议网关。
 *
 * <p>路由发生在 Runtime 与供应商适配器之间，Runtime 因而不需要感知 Responses、
 * Chat Completions 或测试模型的具体请求对象。</p>
 */
public final class RoutingModelGateway implements ModelGateway {
    private final Map<String, ModelGateway> delegates;

    /**
     * 创建并校验供应商路由表。
     *
     * @param delegates 供应商标识到具体模型网关的映射
     */
    public RoutingModelGateway(Map<String, ModelGateway> delegates) {
        Objects.requireNonNull(delegates, "delegates 不能为空");
        Map<String, ModelGateway> copy = new LinkedHashMap<>();
        delegates.forEach((providerId, gateway) -> {
            String normalized = requireText(providerId, "providerId");
            if (copy.putIfAbsent(normalized, Objects.requireNonNull(gateway, "gateway 不能为空"))
                    != null) {
                throw new IllegalArgumentException("重复的模型供应商标识：" + normalized);
            }
        });
        if (copy.isEmpty()) {
            throw new IllegalArgumentException("模型路由表不能为空");
        }
        this.delegates = Map.copyOf(copy);
    }

    /**
     * 把模型请求转发给其供应商标识对应的具体网关。
     *
     * @param request Provider 无关模型请求
     * @param cancellationSignal 协作式取消信号
     * @return 具体供应商返回的标准模型步骤
     */
    @Override
    public ModelStep generate(ModelRequest request, CancellationSignal cancellationSignal) {
        Objects.requireNonNull(request, "request 不能为空");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        String providerId = request.modelRef().providerId();
        ModelGateway delegate = delegates.get(providerId);
        if (delegate == null) {
            throw new ModelException(
                    ModelErrorKind.UNSUPPORTED_CAPABILITY,
                    "没有启用模型供应商：" + providerId
            );
        }
        return delegate.generate(request, cancellationSignal);
    }

    /**
     * 返回当前已经启用的供应商标识集合。
     *
     * @return 不可变供应商标识集合
     */
    public Set<String> providerIds() {
        return delegates.keySet();
    }

    /**
     * 判断指定供应商是否已经启用。
     *
     * @param providerId 供应商标识
     * @return 已启用时为 {@code true}
     */
    public boolean supports(String providerId) {
        return delegates.containsKey(providerId);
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
}
