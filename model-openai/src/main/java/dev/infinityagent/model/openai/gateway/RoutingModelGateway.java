package dev.infinityagent.model.openai.gateway;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.ModelProviderCatalog;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.info.ModelInfoCatalog;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.model.stream.ModelResponseStream;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 根据模型请求中的供应商标识选择具体协议网关。
 *
 * <p>路由发生在 Runtime 与供应商适配器之间，Runtime 因而不需要感知 Responses、
 * Chat Completions 或测试模型的具体请求对象。</p>
 */
public final class RoutingModelGateway implements ModelGateway, ModelProviderCatalog, ModelInfoCatalog {
    private final Map<String, ModelGateway> delegates;
    private final Map<dev.infinityagent.domain.model.ModelRef, ModelInfo> modelInfos;

    /**
     * 创建并校验供应商路由表。
     *
     * @param delegates 供应商标识到具体模型网关的映射
     */
    public RoutingModelGateway(
            Map<String, ModelGateway> delegates,
            Map<dev.infinityagent.domain.model.ModelRef, ModelInfo> modelInfos
    ) {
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
        Objects.requireNonNull(modelInfos, "modelInfos 不能为空");
        Map<dev.infinityagent.domain.model.ModelRef, ModelInfo> infoCopy = new LinkedHashMap<>();
        modelInfos.forEach((modelRef, modelInfo) -> {
            Objects.requireNonNull(modelRef, "modelRef 不能为空");
            Objects.requireNonNull(modelInfo, "modelInfo 不能为空");
            if (!modelRef.equals(modelInfo.modelRef())) {
                throw new IllegalArgumentException("模型目录键与 ModelInfo.modelRef 不一致");
            }
            if (!copy.containsKey(modelRef.providerId())) {
                throw new IllegalArgumentException("模型没有对应的供应商路由：" + modelRef);
            }
            if (infoCopy.putIfAbsent(modelRef, modelInfo) != null) {
                throw new IllegalArgumentException("重复模型配置：" + modelRef);
            }
        });
        if (infoCopy.isEmpty()) {
            throw new IllegalArgumentException("模型目录不能为空");
        }
        this.modelInfos = Map.copyOf(infoCopy);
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
        return requireDelegate(request, cancellationSignal).generate(request, cancellationSignal);
    }

    /**
     * 路由模型请求的权威类型化事件流。
     *
     * @param request Provider 无关模型请求
     * @param cancellationSignal 协作式取消信号
     * @return 具体供应商返回的模型事件流
     */
    @Override
    public ModelResponseStream openStream(
            ModelRequest request,
            CancellationSignal cancellationSignal
    ) {
        return requireDelegate(request, cancellationSignal).openStream(request, cancellationSignal);
    }

    /**
     * 校验请求和取消信号，并返回供应商对应的网关。
     */
    private ModelGateway requireDelegate(
            ModelRequest request,
            CancellationSignal cancellationSignal
    ) {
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
        return delegate;
    }

    /**
     * 返回当前已经启用的供应商标识集合。
     *
     * @return 不可变供应商标识集合
     */
    @Override
    public Set<String> providerIds() {
        return delegates.keySet();
    }

    /**
     * 判断指定供应商是否已经启用。
     *
     * @param providerId 供应商标识
     * @return 已启用时为 {@code true}
     */
    @Override
    public boolean supports(String providerId) {
        return delegates.containsKey(providerId);
    }

    /**
     * 返回指定模型在 Turn 中冻结使用的协议与能力信息。
     *
     * @param modelRef 模型引用
     * @return 静态模型信息
     */
    @Override
    public ModelInfo require(dev.infinityagent.domain.model.ModelRef modelRef) {
        ModelInfo modelInfo = modelInfos.get(Objects.requireNonNull(modelRef, "modelRef 不能为空"));
        if (modelInfo == null) {
            throw new ModelException(
                    ModelErrorKind.UNSUPPORTED_CAPABILITY,
                    "没有登记模型：" + modelRef.providerId() + "/" + modelRef.modelId()
            );
        }
        return modelInfo;
    }

    /**
     * 返回当前路由节点已启用、已登记的稳定模型目录。
     *
     * @return 按 providerId/modelId 排序的不可变目录
     */
    @Override
    public List<ModelInfo> list() {
        return modelInfos.values().stream()
                .sorted(Comparator
                        .comparing((ModelInfo info) -> info.modelRef().providerId())
                        .thenComparing(info -> info.modelRef().modelId()))
                .toList();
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
