package dev.infinityagent.tool.catalog;

import java.util.List;
import java.util.Objects;

/**
 * 保存渐进工具发现需要的命名空间、暴露方式和检索关键词。
 *
 * @param namespace 工具所属稳定命名空间
 * @param exposure 模型目录暴露方式
 * @param keywords 用于工具搜索的紧凑关键词
 */
public record ToolCatalogMetadata(
        String namespace,
        ToolExposure exposure,
        List<String> keywords
) {
    /** 校验命名空间、暴露方式和关键词。 */
    public ToolCatalogMetadata {
        namespace = Objects.requireNonNull(namespace, "namespace 不能为空").strip();
        Objects.requireNonNull(exposure, "exposure 不能为空");
        keywords = List.copyOf(Objects.requireNonNull(keywords, "keywords 不能为空"));
        if (namespace.isEmpty()) {
            throw new IllegalArgumentException("namespace 不能为空白");
        }
    }

    /** 返回现有内置工具的直接暴露默认值。 */
    public static ToolCatalogMetadata direct() {
        return new ToolCatalogMetadata("builtin", ToolExposure.DIRECT, List.of());
    }
}
