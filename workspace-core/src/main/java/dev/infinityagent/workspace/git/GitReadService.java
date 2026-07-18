
package dev.infinityagent.workspace.git;

import dev.infinityagent.workspace.config.WorkspaceLimits;
import dev.infinityagent.workspace.context.Utf8Text;
import dev.infinityagent.workspace.context.WorkspaceHashing;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import dev.infinityagent.workspace.path.WorkspacePathResolver;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 通过固定参数数组执行有界 Git 只读命令。
 *
 * <p>该服务从不启动 Shell，不允许模型提供子命令或选项，也关闭终端凭证提示。模型只能
 * 提供经过工作区路径策略校验的可选路径参数。</p>
 */
public final class GitReadService {
    private static final String ZERO_HEAD = "0000000000000000000000000000000000000000";
    private final WorkspacePathResolver pathResolver;
    private final WorkspaceLimits limits;

    /**
     * 创建 Git 只读服务。
     *
     * @param pathResolver 工作区路径解析器
     * @param limits 工作区硬限制
     */
    public GitReadService(WorkspacePathResolver pathResolver, WorkspaceLimits limits) {
        this.pathResolver = Objects.requireNonNull(pathResolver, "pathResolver 不能为空");
        this.limits = Objects.requireNonNull(limits, "limits 不能为空");
    }

    /**
     * 读取当前分支、头提交和 porcelain 文件状态。
     *
     * @param workspace 工作区描述
     * @return Git 状态快照
     */
    public GitStatusSnapshot status(WorkspaceDescriptor workspace) {
        Path repositoryRoot = repositoryRoot(workspace);
        GitCommandResult branchResult = execute(workspace, gitCommand(
                "branch", "--show-current"
        )).requireSuccess("读取 Git 分支");
        String branch = branchResult.output().strip();
        if (branch.isEmpty()) {
            branch = "HEAD";
        }
        GitCommandResult headResult = execute(workspace, gitCommand(
                "rev-parse", "--verify", "HEAD"
        ));
        String head = headResult.exitCode() == 0 ? headResult.output().strip() : ZERO_HEAD;
        GitCommandResult statusResult = execute(workspace, gitCommand(
                "status", "--porcelain=v1", "-z",
                "--untracked-files=all", "--ignore-submodules=all"
        )).requireSuccess("读取 Git 状态");
        String parseableStatus = completeStatusRecords(
                statusResult.output(),
                statusResult.truncated()
        );
        List<GitStatusEntry> entries = parseStatus(parseableStatus, workspace, repositoryRoot);
        String canonical = branch + "\n" + head + "\n" + statusResult.fullOutputHash();
        return new GitStatusSnapshot(
                branch,
                head,
                entries,
                branchResult.truncated() || headResult.truncated() || statusResult.truncated(),
                WorkspaceHashing.sha256(canonical)
        );
    }

    /**
     * 读取工作树或暂存区的统一差异，并可限制到一个相对路径。
     *
     * @param workspace 工作区描述
     * @param staged 是否读取暂存区差异
     * @param path 可选工作区相对路径
     * @return 有界统一差异
     */
    public String diff(WorkspaceDescriptor workspace, boolean staged, String path) {
        List<String> command = new ArrayList<>(gitCommand("diff"));
        command.add("--no-ext-diff");
        command.add("--no-color");
        command.add("--unified=3");
        command.add("--no-textconv");
        command.add("--ignore-submodules=all");
        if (staged) {
            command.add("--cached");
        }
        addPathSpec(workspace, command, path);
        GitCommandResult result = execute(workspace, command).requireSuccess("读取 Git 差异");
        String output = result.output();
        if (result.truncated()) {
            output += "\n[Git 差异达到输出字节上限]\n";
        }
        return output.isBlank() ? "[没有 Git 差异]\n" : output;
    }

    /**
     * 读取最近提交历史，并可限制到一个相对路径。
     *
     * @param workspace 工作区描述
     * @param requestedLimit 模型请求的提交数量
     * @param path 可选工作区相对路径
     * @return 最近提交结果
     */
    public GitLogResult log(
            WorkspaceDescriptor workspace,
            int requestedLimit,
            String path
    ) {
        int limit = Math.max(1, Math.min(requestedLimit, 100));
        List<String> command = new ArrayList<>(gitCommand(
                "log", "--no-color", "-n", Integer.toString(limit),
                "--format=%H%x1f%an%x1f%aI%x1f%s"
        ));
        addPathSpec(workspace, command, path);
        GitCommandResult result = execute(workspace, command).requireSuccess("读取 Git 历史");
        List<GitLogEntry> entries = new ArrayList<>();
        for (String line : result.output().split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            String[] fields = line.split("\\u001f", 4);
            if (fields.length != 4) {
                throw new GitReadException("Git 历史输出格式不完整");
            }
            try {
                entries.add(new GitLogEntry(
                        fields[0],
                        fields[1],
                        Instant.parse(fields[2]),
                        fields[3]
                ));
            } catch (DateTimeParseException invalidTime) {
                throw new GitReadException("Git 历史时间格式非法", invalidTime);
            }
        }
        return new GitLogResult(entries, result.truncated());
    }

    /**
     * 计算能够识别已修改和未跟踪文件内容变化的工作区版本。
     *
     * <p>干净仓库由头提交决定；脏文件额外加入安全相对路径、文件长度和 SHA-256。
     * 删除文件保留状态行。这样同一路径未跟踪文件在内容变化后也会产生新版本。</p>
     *
     * @param workspace 工作区描述
     * @param instructionHash 项目指令集合指纹
     * @return 工作区版本指纹
     */
    public String workspaceRevision(
            WorkspaceDescriptor workspace,
            String instructionHash
    ) {
        GitStatusSnapshot snapshot = status(workspace);
        Path repositoryRoot = repositoryRoot(workspace);
        StringBuilder canonical = new StringBuilder()
                .append(snapshot.head()).append('\n')
                .append(snapshot.hash()).append('\n')
                .append(instructionHash).append('\n')
                .append(workspace.workspaceId()).append('\n')
                .append(workspace.relativeCurrentDirectory());
        int hashedEntries = 0;
        for (GitStatusEntry entry : snapshot.entries()) {
            canonical.append('\n').append(entry.render());
            if (hashedEntries >= limits.maxContextDiffEntries()) {
                // 状态文本本身已经进入快照哈希；这里只限制额外文件正文采样，
                // 防止包含海量脏文件的仓库触发无界磁盘读取。
                continue;
            }
            hashedEntries++;
            Path candidate = repositoryRoot.resolve(entry.path()).normalize();
            if (!candidate.startsWith(workspace.root())
                    || !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(candidate)) {
                continue;
            }
            try {
                long size = Files.size(candidate);
                long modifiedAt = Files.getLastModifiedTime(candidate, LinkOption.NOFOLLOW_LINKS)
                        .toMillis();
                canonical.append('|').append(size)
                        .append('|').append(modifiedAt)
                        .append('|').append(hashFilePrefix(candidate, limits.maxSearchFileBytes()));
            } catch (IOException failure) {
                throw new GitReadException("计算工作区版本失败：" + failure.getClass().getSimpleName(), failure);
            }
        }
        return WorkspaceHashing.sha256(canonical.toString());
    }

    /**
     * 解析当前 Git 仓库根目录，并确认真实路径仍位于管理员登记的工作区边界内。
     *
     * <p>porcelain 状态路径相对于 Git 仓库根目录，而不是进程当前工作目录。后续计算
     * 脏文件内容指纹必须使用同一个根目录，否则嵌套工作目录中的内容变化会被遗漏。</p>
     */
    private Path repositoryRoot(WorkspaceDescriptor workspace) {
        GitCommandResult result = execute(workspace, gitCommand(
                "rev-parse", "--show-toplevel"
        )).requireSuccess("解析 Git 仓库根目录");
        try {
            Path root = Path.of(result.output().strip()).toRealPath();
            if (!root.startsWith(workspace.root())) {
                throw new GitReadException("Git 仓库根目录超出工作区边界");
            }
            return root;
        } catch (IOException | RuntimeException failure) {
            if (failure instanceof GitReadException gitFailure) {
                throw gitFailure;
            }
            throw new GitReadException(
                    "解析 Git 仓库根目录失败：" + failure.getClass().getSimpleName(),
                    failure
            );
        }
    }

    /**
     * 创建关闭可执行扩展、子模块递归和可选锁的固定 Git 命令前缀。
     *
     * @param arguments 受代码控制的 Git 子命令和参数
     * @return 可继续追加安全路径参数的命令数组
     */
    private static List<String> gitCommand(String... arguments) {
        List<String> command = new ArrayList<>(List.of(
                "git",
                "--no-optional-locks",
                "-c", "core.fsmonitor=false",
                "-c", "core.quotepath=false",
                "-c", "submodule.recurse=false",
                "-c", "diff.external="
        ));
        command.addAll(List.of(arguments));
        return command;
    }

    /**
     * 返回当前平台的空设备路径，用于彻底禁用用户级 Git 配置。
     */
    private static String nullDevice() {
        return System.getProperty("os.name", "")
                .toLowerCase(Locale.ROOT)
                .contains("win") ? "NUL" : "/dev/null";
    }

    /**
     * 执行固定 Git 参数数组并返回有界合并输出。
     */
    private GitCommandResult execute(
            WorkspaceDescriptor workspace,
            List<String> command
    ) {
        Objects.requireNonNull(workspace, "workspace 不能为空");
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(workspace.currentDirectory().toFile())
                .redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        environment.put("GIT_TERMINAL_PROMPT", "0");
        environment.put("GIT_CONFIG_NOSYSTEM", "1");
        environment.put("GIT_CONFIG_GLOBAL", nullDevice());
        environment.put("GIT_OPTIONAL_LOCKS", "0");
        environment.put("GIT_PAGER", "cat");
        environment.put("PAGER", "cat");
        environment.put("GIT_EXTERNAL_DIFF", "");
        environment.put("LC_ALL", "C");
        Process process = null;
        try {
            process = builder.start();
            Process runningProcess = process;
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            java.security.MessageDigest outputDigest = newSha256();
            AtomicReference<GitReadException> readerFailure = new AtomicReference<>();
            Thread reader = Thread.ofVirtual().start(() -> {
                try {
                    copyBounded(runningProcess.getInputStream(), output, outputDigest);
                } catch (GitReadException failure) {
                    // join 不会自动传播虚拟线程异常，必须显式回传给执行线程。
                    readerFailure.set(failure);
                }
            });
            boolean finished = process.waitFor(
                    limits.gitCommandTimeout().toMillis(),
                    TimeUnit.MILLISECONDS
            );
            if (!finished) {
                process.destroyForcibly();
                try {
                    process.getInputStream().close();
                } catch (IOException ignored) {
                    // 超时是主错误，管道关闭失败不覆盖超时语义。
                }
                reader.join(Math.max(1_000L, limits.gitCommandTimeout().toMillis()));
                if (reader.isAlive()) {
                    reader.interrupt();
                }
                throw new GitReadException("Git 只读命令执行超时");
            }
            reader.join();
            if (readerFailure.get() != null) {
                throw readerFailure.get();
            }
            byte[] bytes = output.toByteArray();
            boolean truncated = bytes.length > limits.maxGitOutputBytes();
            String text = Utf8Text.decodePrefix(
                    bytes,
                    limits.maxGitOutputBytes(),
                    "Git 输出"
            );
            return new GitCommandResult(
                    process.exitValue(),
                    text,
                    truncated,
                    HexFormat.of().formatHex(outputDigest.digest())
            );
        } catch (InterruptedException interrupted) {
            // 上层任务中断时必须同步终止子进程，避免已经失去 Runtime 所有权的 Git
            // 命令继续占用文件句柄或工作区资源。
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                try {
                    process.getInputStream().close();
                } catch (IOException ignored) {
                    // 中断语义优先，关闭管道失败只影响资源回收，不替换主异常。
                }
            }
            Thread.currentThread().interrupt();
            throw new GitReadException("等待 Git 只读命令时被中断", interrupted);
        } catch (IOException failure) {
            throw new GitReadException("启动 Git 只读命令失败：" + failure.getClass().getSimpleName(), failure);
        }
    }

    /**
     * 复制命令输出，并多保留一个字节用于判断截断。
     */
    private void copyBounded(
            InputStream input,
            ByteArrayOutputStream output,
            java.security.MessageDigest digest
    ) {
        byte[] buffer = new byte[8192];
        int maximum = limits.maxGitOutputBytes() == Integer.MAX_VALUE
                ? Integer.MAX_VALUE
                : limits.maxGitOutputBytes() + 1;
        try (input) {
            int read;
            while ((read = input.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
                // 即使已经达到保存上限，也要继续排空进程管道。否则大输出命令可能因为
                // 子进程阻塞写管道而被误判为超时，而不是形成一个明确的截断结果。
                int remaining = maximum - output.size();
                if (remaining > 0) {
                    output.write(buffer, 0, Math.min(read, remaining));
                }
            }
        } catch (IOException failure) {
            throw new GitReadException("读取 Git 输出失败：" + failure.getClass().getSimpleName(), failure);
        }
    }

    /**
     * 在输出被字节预算截断时删除最后一个不完整的 NUL 状态记录。
     *
     * <p>Git porcelain {@code -z} 使用 NUL 分隔文件名，可以无歧义承载空格、换行和
     * {@code ->} 等字符。把半条记录交给上下文不仅没有意义，还可能让模型误以为
     * 仓库中存在一个被截断的文件名。完整输出指纹仍由
     * {@link GitCommandResult#fullOutputHash()} 保留，因此删除展示半条不会削弱漂移检测。</p>
     *
     * @param output 已按 UTF-8 边界截断的展示输出
     * @param truncated 是否达到 Git 输出字节上限
     * @return 仅包含完整 NUL 状态记录的输出
     */
    private static String completeStatusRecords(String output, boolean truncated) {
        if (!truncated || output.isEmpty() || output.charAt(output.length() - 1) == '\0') {
            return output;
        }
        int lastSeparator = output.lastIndexOf('\0');
        return lastSeparator < 0 ? "" : output.substring(0, lastSeparator + 1);
    }

    /**
     * 按 Git porcelain 双状态字符解析并过滤敏感路径。
     */
    private List<GitStatusEntry> parseStatus(
            String output,
            WorkspaceDescriptor workspace,
            Path repositoryRoot
    ) {
        List<GitStatusEntry> entries = new ArrayList<>();
        String[] records = output.split("\u0000", -1);
        for (int recordIndex = 0; recordIndex < records.length; recordIndex++) {
            String record = records[recordIndex];
            if (record.isEmpty()) {
                continue;
            }
            if (record.length() < 4 || record.charAt(2) != ' ') {
                throw new GitReadException("Git 状态输出格式不完整");
            }
            char index = record.charAt(0);
            char workTree = record.charAt(1);
            String path = record.substring(3);
            String original = "";
            if (isRenameOrCopy(index, workTree)) {
                // porcelain -z 会省略箭头并把普通格式中的“原路径 -> 新路径”反转为
                // “新路径 NUL 原路径 NUL”，因此第一项是当前路径，第二项是原路径。
                if (recordIndex + 1 >= records.length || records[recordIndex + 1].isEmpty()) {
                    throw new GitReadException("Git 重命名状态缺少原路径");
                }
                original = records[++recordIndex];
            }
            Path candidate = repositoryRoot.resolve(path).normalize();
            if (!candidate.startsWith(workspace.root())
                    || pathResolver.isDenied(workspace, candidate)) {
                continue;
            }
            entries.add(new GitStatusEntry(
                    index,
                    workTree,
                    classify(index, workTree),
                    path.replace('\\', '/'),
                    original.replace('\\', '/')
            ));
        }
        return entries;
    }

    /**
     * 判断 porcelain 状态是否需要额外消费重命名或复制的原路径记录。
     */
    private static boolean isRenameOrCopy(char index, char workTree) {
        return index == 'R' || index == 'C' || workTree == 'R' || workTree == 'C';
    }

    /**
     * 将 porcelain 状态字符归一化为稳定变化类型。
     */
    private static GitChangeKind classify(char index, char workTree) {
        String pair = "" + index + workTree;
        if ("??".equals(pair)) {
            return GitChangeKind.UNTRACKED;
        }
        if (pair.indexOf('U') >= 0 || "AA".equals(pair) || "DD".equals(pair)) {
            return GitChangeKind.CONFLICTED;
        }
        if (pair.indexOf('R') >= 0 || pair.indexOf('C') >= 0) {
            return GitChangeKind.RENAMED;
        }
        if (pair.indexOf('A') >= 0) {
            return GitChangeKind.ADDED;
        }
        if (pair.indexOf('D') >= 0) {
            return GitChangeKind.DELETED;
        }
        if (pair.indexOf('M') >= 0 || pair.indexOf('T') >= 0) {
            return GitChangeKind.MODIFIED;
        }
        return GitChangeKind.OTHER;
    }

    /**
     * 把可选模型路径转换为经过安全校验的 Git 路径参数。
     */
    private void addPathSpec(
            WorkspaceDescriptor workspace,
            List<String> command,
            String path
    ) {
        if (path == null || path.isBlank()) {
            return;
        }
        command.add("--");
        command.add(pathResolver.validateGitPath(workspace, path));
    }

    /**
     * 创建 SHA-256 摘要器；标准 JDK 缺失算法时转换为不可恢复配置错误。
     */
    private static java.security.MessageDigest newSha256() {
        try {
            return java.security.MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", impossible);
        }
    }

    /**
     * 在硬字节预算内计算脏文件内容前缀哈希，避免大文件导致无界磁盘读取。
     */
    private static String hashFilePrefix(Path file, long maximumBytes) throws IOException {
        java.security.MessageDigest digest = newSha256();
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            long remaining = maximumBytes;
            while (remaining > 0) {
                int requested = (int) Math.min(buffer.length, remaining);
                int read = input.read(buffer, 0, requested);
                if (read < 0) {
                    break;
                }
                digest.update(buffer, 0, read);
                remaining -= read;
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
