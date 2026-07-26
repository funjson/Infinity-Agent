package dev.infinityagent.model.info;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 使用不可变映射提供 Turn 级模型信息解析。
 *
 * <p>目录在 Runtime 装配时创建，运行中的 Turn 只使用解析后的 {@link ModelInfo} 快照。</p>
 */
public final class StaticModelInfoCatalog implements ModelInfoCatalog {
    private final Map<ModelRef, ModelInfo> entries;

    /**
     * 创建静态模型目录，并拒绝模型引用与条目内容不一致的配置。
     *
     * @param entries 模型引用到模型信息的映射
     */
    public StaticModelInfoCatalog(Map<ModelRef, ModelInfo> entries) {
        Objects.requireNonNull(entries, "entries 不能为空");
        Map<ModelRef, ModelInfo> copy = new LinkedHashMap<>();
        entries.forEach((modelRef, modelInfo) -> {
            Objects.requireNonNull(modelRef, "modelRef 不能为空");
            Objects.requireNonNull(modelInfo, "modelInfo 不能为空");
            if (!modelRef.equals(modelInfo.modelRef())) {
                throw new IllegalArgumentException("模型目录键与 ModelInfo.modelRef 不一致");
            }
            if (copy.putIfAbsent(modelRef, modelInfo) != null) {
                throw new IllegalArgumentException("重复模型配置：" + modelRef);
            }
        });
        if (copy.isEmpty()) {
            throw new IllegalArgumentException("模型目录不能为空");
        }
        this.entries = Map.copyOf(copy);
    }

    /**
     * 返回指定模型信息；未知模型不会使用供应商级默认能力猜测。
     *
     * @param modelRef 模型引用
     * @return 静态模型信息
     */
    @Override
    public ModelInfo require(ModelRef modelRef) {
        ModelInfo modelInfo = entries.get(Objects.requireNonNull(modelRef, "modelRef 不能为空"));
        if (modelInfo == null) {
            throw new ModelException(
                    ModelErrorKind.UNSUPPORTED_CAPABILITY,
                    "未登记模型：" + modelRef.providerId() + "/" + modelRef.modelId()
            );
        }
        return modelInfo;
    }

    /**
     * 返回稳定排序的模型目录快照。
     *
     * @return 不可变模型信息列表
     */
    @Override
    public List<ModelInfo> list() {
        return entries.values().stream()
                .sorted(Comparator
                        .comparing((ModelInfo info) -> info.modelRef().providerId())
                        .thenComparing(info -> info.modelRef().modelId()))
                .toList();
    }
}
