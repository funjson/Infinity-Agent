package dev.infinityagent.contextsource;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * 描述一个模型可搜索的外部上下文来源。
 *
 * @param name 工具名称
 * @param description 使用场景说明
 * @param inputSchemaJson 严格参数 Schema
 * @param namespace 来源命名空间
 * @param keywords 渐进工具搜索关键词
 * @param networkAccess 是否访问外部网络
 * @param timeout 单次查询超时
 */
public record ContextSourceDefinition(
        String name,
        String description,
        String inputSchemaJson,
        String namespace,
        List<String> keywords,
        boolean networkAccess,
        Duration timeout
) {
    /** 校验来源标识、Schema、关键词和超时。 */
    public ContextSourceDefinition {
        name = requireText(name, "name");
        description = requireText(description, "description");
        inputSchemaJson = requireText(inputSchemaJson, "inputSchemaJson");
        namespace = requireText(namespace, "namespace");
        keywords = List.copyOf(Objects.requireNonNull(keywords, "keywords 不能为空"));
        Objects.requireNonNull(timeout, "timeout 不能为空");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout 必须为正数");
        }
    }

    /** 校验普通文本字段。 */
    private static String requireText(String value, String field) {
        String normalized = Objects.requireNonNull(value, field + " 不能为空").strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
