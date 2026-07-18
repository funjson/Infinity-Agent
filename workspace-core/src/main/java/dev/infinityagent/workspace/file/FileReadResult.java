package dev.infinityagent.workspace.file;

import java.util.List;
import java.util.Objects;

/**
 * 保存带行号的文本文件读取结果和截断原因。
 */
public record FileReadResult(
        String path,
        int startLine,
        int endLine,
        List<String> numberedLines,
        boolean truncatedByBytes,
        boolean truncatedByLines
) {
    /**
     * 校验文件路径、行号范围和不可变行集合。
     */
    public FileReadResult {
        Objects.requireNonNull(path, "path 不能为空");
        numberedLines = List.copyOf(Objects.requireNonNull(numberedLines, "numberedLines 不能为空"));
        if (startLine < 1 || endLine < startLine - 1) {
            throw new IllegalArgumentException("文件读取行号范围非法");
        }
    }

    /**
     * 渲染包含文件路径、实际行范围和截断提示的模型可见文本。
     *
     * @return 带行号文件内容
     */
    public String render() {
        StringBuilder output = new StringBuilder();
        output.append("file=").append(path)
                .append(" lines=").append(startLine).append('-').append(endLine)
                .append('\n');
        numberedLines.forEach(line -> output.append(line).append('\n'));
        if (truncatedByBytes) {
            output.append("[文件内容达到字节上限；请缩小行号范围]\n");
        }
        if (truncatedByLines) {
            output.append("[文件内容达到行数上限；请继续读取后续行]\n");
        }
        return output.toString();
    }
}
