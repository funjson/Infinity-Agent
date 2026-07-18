
package dev.infinityagent.workspace.git;

import java.util.Objects;

/**
 * 保存一个固定 Git 只读命令的退出码、标准输出和截断状态。
 *
 * @param exitCode 进程退出码
 * @param output 合并后的有界输出
 * @param truncated 是否达到输出字节上限
 * @param fullOutputHash 完整输出在流式排空过程中的 SHA-256；即使展示文本截断也保持精确
 */
public record GitCommandResult(
        int exitCode,
        String output,
        boolean truncated,
        String fullOutputHash
) {
    /**
     * 校验 Git 命令输出不为空对象。
     */
    public GitCommandResult {
        output = Objects.requireNonNull(output, "output 不能为空");
        fullOutputHash = Objects.requireNonNull(fullOutputHash, "fullOutputHash 不能为空");
        if (!fullOutputHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("fullOutputHash 必须是小写 SHA-256");
        }
    }

    /**
     * 要求 Git 命令成功，否则抛出不暴露宿主机路径的稳定错误。
     *
     * @param operation 操作名称
     * @return 当前结果
     */
    public GitCommandResult requireSuccess(String operation) {
        if (exitCode != 0) {
            String summary = output.isBlank() ? "无错误输出" : firstLine(output);
            throw new GitReadException(operation + "失败，exitCode=" + exitCode + "，" + summary);
        }
        return this;
    }

    /**
     * 只保留错误输出第一行，避免把仓库路径或大段诊断泄露给模型。
     */
    private static String firstLine(String value) {
        int lineBreak = value.indexOf('\n');
        String line = lineBreak < 0 ? value : value.substring(0, lineBreak);
        return line.length() <= 240 ? line : line.substring(0, 240) + "…";
    }
}
