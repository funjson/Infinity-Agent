package dev.infinityagent.workspace.file;

import java.util.Objects;

/**
 * 描述文本搜索命中的文件、行号和有界行内容。
 */
public record TextSearchHit(
        String path,
        int lineNumber,
        String line
) {
    /**
     * 校验命中路径、正行号和非空文本。
     */
    public TextSearchHit {
        Objects.requireNonNull(path, "path 不能为空");
        Objects.requireNonNull(line, "line 不能为空");
        if (lineNumber < 1) {
            throw new IllegalArgumentException("lineNumber 必须为正数");
        }
    }
}
