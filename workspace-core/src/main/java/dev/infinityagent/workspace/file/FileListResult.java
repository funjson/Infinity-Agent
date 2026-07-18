package dev.infinityagent.workspace.file;

import dev.infinityagent.workspace.model.WorkspaceFileEntry;

import java.util.List;
import java.util.Objects;

/**
 * 保存一次有界文件列表查询的条目和截断状态。
 */
public record FileListResult(
        String basePath,
        List<WorkspaceFileEntry> entries,
        boolean truncated
) {
    /**
     * 校验列表基准路径，并把返回条目复制为不可变集合。
     */
    public FileListResult {
        Objects.requireNonNull(basePath, "basePath 不能为空");
        entries = List.copyOf(Objects.requireNonNull(entries, "entries 不能为空"));
    }

    /**
     * 渲染模型可读的稳定文件列表，并显式标记目录、文件和符号链接。
     *
     * @return 有界文本结果
     */
    public String render() {
        StringBuilder output = new StringBuilder();
        output.append("base=").append(basePath).append('\n');
        for (WorkspaceFileEntry entry : entries) {
            output.append(switch (entry.type()) {
                case FILE -> "F";
                case DIRECTORY -> "D";
                case SYMBOLIC_LINK -> "L";
            });
            output.append('\t').append(entry.path());
            if (entry.type() == dev.infinityagent.workspace.model.WorkspaceFileType.FILE) {
                output.append('\t').append(entry.size()).append(" bytes");
            }
            output.append('\n');
        }
        if (truncated) {
            output.append("[结果已达到条目上限，请缩小 path 或 maxDepth]\n");
        }
        return output.toString();
    }
}
