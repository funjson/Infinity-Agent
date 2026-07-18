
package dev.infinityagent.workspace.git;

import java.util.Objects;

/**
 * 保存一个 Git 工作树条目的索引状态、工作区状态和安全相对路径。
 *
 * @param indexStatus 索引区状态字符
 * @param workTreeStatus 工作树状态字符
 * @param kind 归一化变化类型
 * @param path 当前路径
 * @param originalPath 重命名前路径；不适用时为空字符串
 */
public record GitStatusEntry(
        char indexStatus,
        char workTreeStatus,
        GitChangeKind kind,
        String path,
        String originalPath
) {
    /**
     * 校验变化类型和相对路径。
     */
    public GitStatusEntry {
        Objects.requireNonNull(kind, "kind 不能为空");
        path = requirePath(path, "path");
        originalPath = originalPath == null ? "" : requireOptionalPath(originalPath);
    }

    /**
     * 渲染与 Git porcelain 相近但路径已经过安全处理的单行状态。
     *
     * @return 模型可见状态行
     */
    public String render() {
        String rename = originalPath.isEmpty() ? "" : displayPath(originalPath) + " -> ";
        return "" + indexStatus + workTreeStatus + " " + rename + displayPath(path);
    }

    /**
     * 校验 Git 路径存在但不去除首尾字符，因为空格可以是合法文件名的一部分。
     */
    private static String requirePath(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        if (value.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }

    /**
     * 校验可选原路径；空字符串表示当前状态不是重命名或复制。
     */
    private static String requireOptionalPath(String value) {
        return value.isEmpty() ? "" : requirePath(value, "originalPath");
    }

    /**
     * 转义路径中的控制字符，确保一个 Git 状态条目只占模型上下文中的一行。
     */
    private static String displayPath(String value) {
        StringBuilder escaped = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (Character.isISOControl(character)) {
                        escaped.append(String.format("\\u%04x", (int) character));
                    } else {
                        escaped.append(character);
                    }
                }
            }
        }
        return escaped.toString();
    }
}
