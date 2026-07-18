package dev.infinityagent.workspace.instruction;

import java.util.Objects;

/**
 * 保存一个从工作区层级中加载的项目指令文档及其来源。
 *
 * @param path 不暴露宿主机绝对路径的工作区相对路径
 * @param contents 实际加载的 UTF-8 文本
 * @param truncated 是否因总预算而被截断
 * @param hash 文档内容指纹
 */
public record ProjectInstructionDocument(
        String path,
        String contents,
        boolean truncated,
        String hash
) {
    /**
     * 校验来源路径、文档正文和内容指纹。
     */
    public ProjectInstructionDocument {
        path = requireText(path, "path");
        contents = Objects.requireNonNull(contents, "contents 不能为空");
        hash = requireText(hash, "hash");
    }

    /**
     * 校验文本参数非空并返回规范化结果。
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
