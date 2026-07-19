
package dev.infinityagent.workspace.config;

import java.time.Duration;
import java.util.Objects;

/**
 * 定义工作区指令、文件检索、Git 查询和模型上下文的硬限制。
 *
 * <p>这些限制属于控制面安全边界。模型传入的参数只能进一步缩小范围，不能扩大本类型
 * 声明的上限，避免超大仓库、生成文件或命令输出无限进入模型上下文。文件读取分别限制
 * 返回正文和为定位起始行而扫描的字节数，使大文件后部可读但定位成本仍然有界。</p>
 */
public record WorkspaceLimits(
        int maxProjectInstructionBytes,
        int maxContextBytes,
        int maxFileReadBytes,
        long maxFileScanBytes,
        int maxFileReadLines,
        int maxListEntries,
        int maxListDepth,
        int maxSearchFiles,
        int maxSearchResults,
        long maxSearchFileBytes,
        int maxGitOutputBytes,
        int maxContextDiffEntries,
        Duration gitCommandTimeout
) {
    /**
     * 校验所有容量、深度和超时均为正数。
     */
    public WorkspaceLimits {
        if (maxProjectInstructionBytes < 1
                || maxContextBytes < 1
                || maxFileReadBytes < 1
                || maxFileScanBytes < 1
                || maxFileReadLines < 1
                || maxListEntries < 1
                || maxListDepth < 1
                || maxSearchFiles < 1
                || maxSearchResults < 1
                || maxSearchFileBytes < 1
                || maxGitOutputBytes < 1
                || maxContextDiffEntries < 1) {
            throw new IllegalArgumentException("工作区限制必须全部为正数");
        }
        Objects.requireNonNull(gitCommandTimeout, "gitCommandTimeout 不能为空");
        if (gitCommandTimeout.isZero() || gitCommandTimeout.isNegative()) {
            throw new IllegalArgumentException("Git 命令超时必须为正数");
        }
    }

    /**
     * 返回适用于本地代码仓库的保守默认限制。
     *
     * @return 默认工作区限制
     */
    public static WorkspaceLimits defaults() {
        return new WorkspaceLimits(
                32 * 1024,
                64 * 1024,
                64 * 1024,
                16L * 1024L * 1024L,
                400,
                500,
                12,
                5_000,
                100,
                1024L * 1024L,
                128 * 1024,
                200,
                Duration.ofSeconds(10)
        );
    }
}
