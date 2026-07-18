package dev.infinityagent.workspace.file;

import java.util.List;
import java.util.Objects;

/**
 * 保存文本搜索命中集合、扫描文件数和截断状态。
 */
public record TextSearchResult(
        List<TextSearchHit> hits,
        int scannedFiles,
        boolean truncated
) {
    /**
     * 复制不可变命中集合，并校验扫描文件数非负。
     */
    public TextSearchResult {
        hits = List.copyOf(Objects.requireNonNull(hits, "hits 不能为空"));
        if (scannedFiles < 0) {
            throw new IllegalArgumentException("scannedFiles 不能为负数");
        }
    }

    /**
     * 渲染形如 {@code path:line: text} 的稳定模型可见结果。
     *
     * @return 文本搜索结果
     */
    public String render() {
        StringBuilder output = new StringBuilder();
        output.append("scannedFiles=").append(scannedFiles)
                .append(" hits=").append(hits.size()).append('\n');
        for (TextSearchHit hit : hits) {
            output.append(hit.path()).append(':')
                    .append(hit.lineNumber()).append(": ")
                    .append(hit.line()).append('\n');
        }
        if (truncated) {
            output.append("[结果已达到上限，请缩小搜索路径或增加查询特异性]\n");
        }
        return output.toString();
    }
}
