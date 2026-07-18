
package dev.infinityagent.workspace.git;

import java.util.List;
import java.util.Objects;

/**
 * 保存工作区当前 Git 分支、头提交和有序文件状态。
 *
 * @param branch 当前分支；游离头时为 {@code HEAD}
 * @param head 当前头提交；无提交仓库时为零值
 * @param entries 文件状态条目
 * @param truncated 状态输出是否被截断
 * @param hash 状态快照指纹
 */
public record GitStatusSnapshot(
        String branch,
        String head,
        List<GitStatusEntry> entries,
        boolean truncated,
        String hash
) {
    /**
     * 校验分支、头提交、条目集合和指纹。
     */
    public GitStatusSnapshot {
        branch = requireText(branch, "branch");
        head = requireText(head, "head");
        entries = List.copyOf(Objects.requireNonNull(entries, "entries 不能为空"));
        hash = requireText(hash, "hash");
    }

    /**
     * 渲染模型可读的 Git 状态，并显式标记输出截断。
     *
     * @return Git 状态文本
     */
    public String render() {
        StringBuilder output = new StringBuilder();
        output.append("branch=").append(branch).append('\n')
                .append("head=").append(head).append('\n')
                .append("changes=").append(entries.size()).append('\n');
        entries.forEach(entry -> output.append(entry.render()).append('\n'));
        if (truncated) {
            output.append("[Git 状态达到输出上限]\n");
        }
        return output.toString();
    }

    /**
     * 校验文本参数非空并返回规范化值。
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
