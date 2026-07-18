
package dev.infinityagent.workspace.git;

import java.util.List;
import java.util.Objects;

/**
 * 保存最近 Git 提交列表和截断状态。
 *
 * @param entries 提交列表
 * @param truncated 输出是否达到字节上限
 */
public record GitLogResult(List<GitLogEntry> entries, boolean truncated) {
    /**
     * 复制不可变提交集合。
     */
    public GitLogResult {
        entries = List.copyOf(Objects.requireNonNull(entries, "entries 不能为空"));
    }

    /**
     * 渲染最近提交列表。
     *
     * @return 模型可见 Git 历史
     */
    public String render() {
        StringBuilder output = new StringBuilder();
        output.append("commits=").append(entries.size()).append('\n');
        entries.forEach(entry -> output.append(entry.render()).append('\n'));
        if (truncated) {
            output.append("[Git 历史达到输出上限]\n");
        }
        return output.toString();
    }
}
