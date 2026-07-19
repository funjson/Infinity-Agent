package dev.infinityagent.workspace;

import dev.infinityagent.workspace.config.WorkspaceLimits;
import dev.infinityagent.workspace.file.BinaryFileDetector;
import dev.infinityagent.workspace.file.FileReadResult;
import dev.infinityagent.workspace.file.TextSearchRequest;
import dev.infinityagent.workspace.file.WorkspaceFileService;
import dev.infinityagent.workspace.git.GitReadException;
import dev.infinityagent.workspace.git.GitReadService;
import dev.infinityagent.workspace.model.WorkspaceDefinition;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import dev.infinityagent.workspace.model.WorkspaceRegistry;
import dev.infinityagent.workspace.path.WorkspacePathResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证阶段四仓库只读工具不会因 Git 路径语义、元数据重定向或输入复杂度突破边界。
 */
final class WorkspaceSecurityTest {

    /**
     * 工作区注册表生成的逻辑相对目录不能随 Windows 路径分隔符变化。
     */
    @Test
    void workspaceDescriptorUsesPortableLogicalPaths() throws Exception {
        try (Fixture fixture = Fixture.gitRepository("module/src")) {
            assertEquals("module/src", fixture.workspace().relativeCurrentDirectory());
            assertEquals("fixture:/module/src", fixture.workspace().displayDirectory());
        }
    }

    /**
     * 无 path 的整仓库差异必须先过滤敏感路径，安全文件仍可正常返回。
     */
    @Test
    void wholeRepositoryDiffFiltersSensitiveFiles() throws Exception {
        try (Fixture fixture = Fixture.gitRepository(".")) {
            fixture.write("safe.txt", "safe-old\n");
            fixture.write(".env", "SECRET=old\n");
            fixture.git("add", "safe.txt", ".env");
            fixture.git("commit", "-m", "add files");
            fixture.write("safe.txt", "safe-new\n");
            fixture.write(".env", "SECRET=must-not-leak\n");

            String diff = fixture.gitService().diff(fixture.workspace(), false, null);

            assertTrue(diff.contains("safe-new"));
            assertFalse(diff.contains(".env"));
            assertFalse(diff.contains("must-not-leak"));
        }
    }

    /**
     * 敏感文件重命名到普通路径时必须同时排除两端，不能借目标路径泄露原正文。
     */
    @Test
    void renameFromSensitivePathIsFilteredAsOneChange() throws Exception {
        try (Fixture fixture = Fixture.gitRepository(".")) {
            fixture.write(".env", "SECRET=must-not-leak\n");
            fixture.git("add", ".env");
            fixture.git("commit", "-m", "add sensitive file");
            fixture.git("mv", ".env", "exported.txt");

            var status = fixture.gitService().status(fixture.workspace());
            String diff = fixture.gitService().diff(fixture.workspace(), true, null);
            String explicitDiff = fixture.gitService().diff(
                    fixture.workspace(),
                    true,
                    "exported.txt"
            );

            assertTrue(status.entries().isEmpty());
            assertEquals("[没有 Git 差异]\n", diff);
            assertEquals("[没有 Git 差异]\n", explicitDiff);
        }
    }

    /**
     * 在支持冒号文件名的平台上验证 Git pathspec magic 被当作普通文件名。
     */
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void modelPathIsAlwaysALiteralGitPathspec() throws Exception {
        try (Fixture fixture = Fixture.gitRepository("module")) {
            fixture.write("README.md", "root changed\n");

            String diff = fixture.gitService().diff(
                    fixture.workspace(),
                    false,
                    ":(top)README.md"
            );

            assertEquals("[没有 Git 差异]\n", diff);
        }
    }

    /**
     * 链接工作树把 Git 元数据放到已登记根目录之外时必须关闭失败。
     */
    @Test
    void externalGitDirectoryIsRejected() throws Exception {
        Path owner = Files.createTempDirectory("infinity-agent-owner-");
        Path linked = owner.resolveSibling(owner.getFileName() + "-linked");
        try {
            runGit(owner, "init", "-b", "main");
            runGit(owner, "config", "user.name", "Infinity Agent Test");
            runGit(owner, "config", "user.email", "infinity-agent@example.invalid");
            Files.writeString(owner.resolve("README.md"), "initial\n", StandardCharsets.UTF_8);
            runGit(owner, "add", "README.md");
            runGit(owner, "commit", "-m", "initial");
            runGit(owner, "worktree", "add", "-b", "linked", linked.toString());
            WorkspaceDescriptor workspace = descriptor(linked, ".");
            GitReadService service = new GitReadService(
                    new WorkspacePathResolver(),
                    WorkspaceLimits.defaults()
            );

            assertThrows(GitReadException.class, () -> service.status(workspace));
        } finally {
            deleteTree(linked);
            deleteTree(owner);
        }
    }

    /**
     * 仓库配置的对象替代目录不能把 Git 对象读取重定向到工作区之外。
     */
    @Test
    void externalObjectAlternateIsRejected() throws Exception {
        Path alternate = Files.createTempDirectory("infinity-agent-alternate-");
        try (Fixture fixture = Fixture.gitRepository(".")) {
            Path info = fixture.root().resolve(".git/objects/info");
            Files.createDirectories(info);
            Files.writeString(
                    info.resolve("alternates"),
                    alternate.toString() + System.lineSeparator(),
                    StandardCharsets.UTF_8
            );

            assertThrows(
                    GitReadException.class,
                    () -> fixture.gitService().status(fixture.workspace())
            );
        } finally {
            deleteTree(alternate);
        }
    }

    /**
     * 单次输出预算只限制返回窗口，不能阻止读取同一大文件后部的指定行。
     */
    @Test
    void readFileCanReachLinesBeyondTheOutputPrefix() throws Exception {
        WorkspaceLimits limits = limits(4_096, 2L * 1024L * 1024L);
        try (Fixture fixture = Fixture.gitRepository(".", limits)) {
            StringBuilder contents = new StringBuilder();
            for (int line = 1; line <= 2_000; line++) {
                contents.append(String.format("%04d-%096d%n", line, line));
            }
            fixture.write("large.txt", contents.toString());

            FileReadResult result = fixture.fileService().readFile(
                    fixture.workspace(),
                    "large.txt",
                    1_900,
                    1_901
            );

            assertEquals(1_900, result.startLine());
            assertEquals(1_901, result.endLine());
            assertTrue(result.numberedLines().getFirst().contains("1900-"));
            assertFalse(result.truncatedByScanBudget());
        }
    }

    /**
     * 行号定位超过独立扫描预算时必须显式截断，不能退化为无界扫描。
     */
    @Test
    void readFileReportsTheScanBudgetBoundary() throws Exception {
        WorkspaceLimits limits = limits(4_096, 1_024);
        try (Fixture fixture = Fixture.gitRepository(".", limits)) {
            fixture.write("large.txt", "line-content\n".repeat(1_000));

            FileReadResult result = fixture.fileService().readFile(
                    fixture.workspace(),
                    "large.txt",
                    900,
                    901
            );

            assertTrue(result.numberedLines().isEmpty());
            assertTrue(result.truncatedByScanBudget());
            assertTrue(result.render().contains("文件扫描上限"));
        }
    }

    /**
     * 正则搜索使用线性时间 RE2 语义，典型回溯表达式不能长期占用执行线程。
     */
    @Test
    void regularExpressionSearchHasLinearTimeSemantics() throws Exception {
        try (Fixture fixture = Fixture.gitRepository(".")) {
            fixture.write("input.txt", "a".repeat(200_000) + "X\n");

            assertTimeout(Duration.ofSeconds(2), () -> fixture.fileService().searchText(
                    fixture.workspace(),
                    new TextSearchRequest("(a+)+$", ".", true, true, 10),
                    () -> { }
            ));
        }
    }

    /**
     * RE2 不支持的反向引用应作为参数错误返回，而不是退回 JDK 回溯引擎。
     */
    @Test
    void unsupportedBacktrackingRegexFeatureIsRejected() throws Exception {
        try (Fixture fixture = Fixture.gitRepository(".")) {
            assertThrows(IllegalArgumentException.class, () -> fixture.fileService().searchText(
                    fixture.workspace(),
                    new TextSearchRequest("(a)\\1", ".", true, true, 10),
                    () -> { }
            ));
        }
    }

    /**
     * 创建只覆盖文件读取预算的测试限制。
     */
    private static WorkspaceLimits limits(int outputBytes, long scanBytes) {
        WorkspaceLimits defaults = WorkspaceLimits.defaults();
        return new WorkspaceLimits(
                defaults.maxProjectInstructionBytes(),
                defaults.maxContextBytes(),
                outputBytes,
                scanBytes,
                defaults.maxFileReadLines(),
                defaults.maxListEntries(),
                defaults.maxListDepth(),
                defaults.maxSearchFiles(),
                defaults.maxSearchResults(),
                defaults.maxSearchFileBytes(),
                defaults.maxGitOutputBytes(),
                defaults.maxContextDiffEntries(),
                defaults.gitCommandTimeout()
        );
    }

    /**
     * 创建指向指定真实根目录的工作区描述。
     */
    private static WorkspaceDescriptor descriptor(Path root, String workingDirectory) {
        return new WorkspaceRegistry(List.of(
                new WorkspaceDefinition("fixture", root, workingDirectory)
        )).resolve("fixture", workingDirectory);
    }

    /**
     * 执行测试夹具需要的固定 Git 准备命令。
     */
    private static void runGit(Path directory, String... arguments) throws Exception {
        java.util.ArrayList<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command)
                .directory(directory.toFile())
                .redirectErrorStream(true)
                .start();
        String output;
        try (java.io.InputStream input = process.getInputStream()) {
            output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (process.waitFor() != 0) {
            throw new IllegalStateException("Git 测试准备失败：" + output);
        }
    }

    /**
     * 递归删除测试目录，并清除 Git for Windows 对象文件的只读属性。
     */
    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                    throws IOException {
                try {
                    Files.setAttribute(file, "dos:readonly", false);
                } catch (IOException | UnsupportedOperationException ignored) {
                    // 非 Windows 文件系统没有 DOS 只读属性。
                }
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException failure)
                    throws IOException {
                if (failure != null) {
                    throw failure;
                }
                Files.deleteIfExists(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * 提供包含真实 Git 仓库、安全服务和确定性回收逻辑的测试夹具。
     */
    private static final class Fixture implements AutoCloseable {
        private final Path root;
        private final WorkspaceDescriptor workspace;
        private final WorkspaceFileService fileService;
        private final GitReadService gitService;

        /**
         * 创建并提交一个最小 Git 仓库。
         */
        private Fixture(String workingDirectory, WorkspaceLimits limits) throws Exception {
            root = Files.createTempDirectory("infinity-agent-security-");
            Files.createDirectories(root.resolve(workingDirectory));
            runGit(root, "init", "-b", "main");
            runGit(root, "config", "user.name", "Infinity Agent Test");
            runGit(root, "config", "user.email", "infinity-agent@example.invalid");
            write("README.md", "initial\n");
            runGit(root, "add", "README.md");
            runGit(root, "commit", "-m", "initial");
            workspace = descriptor(root, workingDirectory);
            WorkspacePathResolver resolver = new WorkspacePathResolver();
            fileService = new WorkspaceFileService(resolver, new BinaryFileDetector(), limits);
            gitService = new GitReadService(resolver, limits);
        }

        /**
         * 使用默认限制创建 Git 夹具。
         */
        private static Fixture gitRepository(String workingDirectory) throws Exception {
            return new Fixture(workingDirectory, WorkspaceLimits.defaults());
        }

        /**
         * 使用指定限制创建 Git 夹具。
         */
        private static Fixture gitRepository(
                String workingDirectory,
                WorkspaceLimits limits
        ) throws Exception {
            return new Fixture(workingDirectory, limits);
        }

        /**
         * 返回夹具根目录。
         */
        private Path root() {
            return root;
        }

        /**
         * 返回工作区描述。
         */
        private WorkspaceDescriptor workspace() {
            return workspace;
        }

        /**
         * 返回文件服务。
         */
        private WorkspaceFileService fileService() {
            return fileService;
        }

        /**
         * 返回 Git 服务。
         */
        private GitReadService gitService() {
            return gitService;
        }

        /**
         * 写入 UTF-8 测试文件并创建父目录。
         */
        private void write(String relativePath, String contents) throws IOException {
            Path file = root.resolve(relativePath);
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, contents, StandardCharsets.UTF_8);
        }

        /**
         * 执行测试准备需要的 Git 命令。
         */
        private void git(String... arguments) throws Exception {
            runGit(root, arguments);
        }

        /**
         * 删除完整测试仓库。
         */
        @Override
        public void close() throws IOException {
            deleteTree(root);
        }
    }
}
