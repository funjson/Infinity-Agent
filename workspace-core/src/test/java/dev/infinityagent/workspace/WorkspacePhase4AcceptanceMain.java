package dev.infinityagent.workspace;

import dev.infinityagent.workspace.config.WorkspaceLimits;
import dev.infinityagent.workspace.context.ContextChangeKind;
import dev.infinityagent.workspace.context.RepositoryContextDiff;
import dev.infinityagent.workspace.context.RepositoryContextService;
import dev.infinityagent.workspace.context.RepositoryContextSnapshot;
import dev.infinityagent.workspace.file.BinaryFileDetector;
import dev.infinityagent.workspace.file.FileListResult;
import dev.infinityagent.workspace.file.FileReadResult;
import dev.infinityagent.workspace.file.TextSearchRequest;
import dev.infinityagent.workspace.file.TextSearchResult;
import dev.infinityagent.workspace.file.WorkspaceFileService;
import dev.infinityagent.workspace.git.GitLogResult;
import dev.infinityagent.workspace.git.GitReadService;
import dev.infinityagent.workspace.git.GitStatusSnapshot;
import dev.infinityagent.workspace.instruction.ProjectInstructionLoader;
import dev.infinityagent.workspace.instruction.ProjectInstructionSet;
import dev.infinityagent.workspace.model.WorkspaceDefinition;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import dev.infinityagent.workspace.model.WorkspaceRegistry;
import dev.infinityagent.workspace.path.WorkspaceAccessException;
import dev.infinityagent.workspace.path.WorkspaceAccessFailure;
import dev.infinityagent.workspace.path.WorkspacePathResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * 不依赖第三方测试框架的阶段四工作区、项目指令、Git 和上下文验收套件。
 */
public final class WorkspacePhase4AcceptanceMain {
    private static int passed;

    private WorkspacePhase4AcceptanceMain() {
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        run("项目指令按根目录到当前目录合并", WorkspacePhase4AcceptanceMain::instructionHierarchy);
        run("同目录 override 指令优先", WorkspacePhase4AcceptanceMain::instructionOverrideWins);
        run("项目指令支持低优先级后备文件", WorkspacePhase4AcceptanceMain::instructionFallback);
        run("项目指令遵守 UTF-8 总字节预算", WorkspacePhase4AcceptanceMain::instructionBudget);
        run("拒绝绝对路径", WorkspacePhase4AcceptanceMain::absolutePathDenied);
        run("拒绝父目录跳转", WorkspacePhase4AcceptanceMain::parentTraversalDenied);
        run("拒绝敏感文件和敏感工作目录", WorkspacePhase4AcceptanceMain::sensitivePathDenied);
        run("拒绝读取符号链接", WorkspacePhase4AcceptanceMain::symbolicLinkDenied);
        run("UTF-8 截断保持中文字符完整", WorkspacePhase4AcceptanceMain::utf8BoundaryPreserved);
        run("拒绝二进制文件", WorkspacePhase4AcceptanceMain::binaryFileDenied);
        run("文件列表有界排序且路径可回用", WorkspacePhase4AcceptanceMain::fileListBoundedAndReusable);
        run("文件读取返回稳定行号和行数上限", WorkspacePhase4AcceptanceMain::fileReadLineBudget);
        run("文本搜索遵守文件数与命中数预算", WorkspacePhase4AcceptanceMain::textSearchBudget);
        run("Git 状态包含分支头提交和变化", WorkspacePhase4AcceptanceMain::gitStatus);
        run("Git 状态截断后仍识别尾部变化", WorkspacePhase4AcceptanceMain::gitTruncatedOutputChangesHash);
        run("Git 状态安全保留并转义特殊路径", WorkspacePhase4AcceptanceMain::gitStatusEscapesSpecialPath);
        run("Git NUL 状态正确解析重命名顺序", WorkspacePhase4AcceptanceMain::gitStatusRenameOrder);
        run("Git 差异支持已删除路径", WorkspacePhase4AcceptanceMain::gitDiffDeletedPath);
        run("Git 历史返回结构化提交", WorkspacePhase4AcceptanceMain::gitLog);
        run("工作区版本识别同路径未跟踪内容变化", WorkspacePhase4AcceptanceMain::workspaceRevisionTracksContent);
        run("仓库上下文包含稳定安全分区", WorkspacePhase4AcceptanceMain::contextSections);
        run("仓库上下文总字节预算为硬上限", WorkspacePhase4AcceptanceMain::contextBudget);
        run("上下文差异仅报告变化分区", WorkspacePhase4AcceptanceMain::contextDiff);
        run("非 Git 工作目录降级为稳定只读上下文", WorkspacePhase4AcceptanceMain::nonGitContext);

        System.out.println("S4 WORKSPACE 验收通过：" + passed + " 个用例");
    }

    private static void instructionHierarchy() throws Exception {
        try (Fixture fixture = new Fixture("module/service", WorkspaceLimits.defaults())) {
            fixture.write("AGENTS.md", "根规则");
            fixture.write("module/AGENTS.md", "模块规则");
            ProjectInstructionSet instructions = fixture.instructionLoader(List.of()).load(fixture.workspace());

            checkEquals(2, instructions.documents().size(), "指令文档数量");
            checkEquals("AGENTS.md", instructions.documents().get(0).path(), "根指令顺序");
            checkEquals("module/AGENTS.md", instructions.documents().get(1).path(), "模块指令顺序");
            check(instructions.renderModelContext().contains("根规则"), "缺少根规则");
            check(instructions.renderModelContext().contains("模块规则"), "缺少模块规则");
        }
    }

    private static void instructionOverrideWins() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            fixture.write("AGENTS.md", "普通规则");
            fixture.write("AGENTS.override.md", "覆盖规则");
            ProjectInstructionSet instructions = fixture.instructionLoader(List.of()).load(fixture.workspace());

            checkEquals(1, instructions.documents().size(), "同目录只能选择一个指令文件");
            checkEquals("AGENTS.override.md", instructions.documents().getFirst().path(), "覆盖文件优先");
            check(instructions.renderModelContext().contains("覆盖规则"), "覆盖内容缺失");
            check(!instructions.renderModelContext().contains("普通规则"), "普通指令不应同时加载");
        }
    }

    private static void instructionFallback() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            fixture.write("INSTRUCTIONS.md", "后备规则");
            ProjectInstructionSet instructions = fixture
                    .instructionLoader(List.of("INSTRUCTIONS.md"))
                    .load(fixture.workspace());

            checkEquals("INSTRUCTIONS.md", instructions.documents().getFirst().path(), "后备文件来源");
            check(instructions.renderModelContext().contains("后备规则"), "后备规则缺失");
        }
    }

    private static void instructionBudget() throws Exception {
        WorkspaceLimits limits = limits(9, 4096, 4096, 100, 100, 6, 100, 20, 4096, 4096, 20);
        try (Fixture fixture = new Fixture(".", limits)) {
            fixture.write("AGENTS.md", "中文🙂ABC");
            ProjectInstructionSet instructions = fixture.instructionLoader(List.of()).load(fixture.workspace());

            check(instructions.totalBytes() <= 9, "项目指令超过硬预算");
            check(instructions.documents().getFirst().truncated(), "项目指令应标记截断");
            checkEquals("中文", instructions.documents().getFirst().contents(), "UTF-8 边界截断");
        }
    }

    private static void absolutePathDenied() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            expectAccessFailure(
                    WorkspaceAccessFailure.ABSOLUTE_PATH_DENIED,
                    () -> fixture.pathResolver().resolveFile(fixture.workspace(), fixture.root().resolve("README.md").toString())
            );
        }
    }

    private static void parentTraversalDenied() throws Exception {
        try (Fixture fixture = new Fixture("module/service", WorkspaceLimits.defaults())) {
            expectAccessFailure(
                    WorkspaceAccessFailure.PARENT_TRAVERSAL_DENIED,
                    () -> fixture.pathResolver().resolveFile(fixture.workspace(), "../README.md")
            );
        }
    }

    private static void sensitivePathDenied() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            fixture.write(".env", "TOKEN=secret");
            expectAccessFailure(
                    WorkspaceAccessFailure.SENSITIVE_PATH_DENIED,
                    () -> fixture.pathResolver().resolveFile(fixture.workspace(), ".env")
            );
            expectAccessFailure(
                    WorkspaceAccessFailure.SENSITIVE_PATH_DENIED,
                    () -> fixture.registry().resolve("fixture", ".git")
            );
        }
    }

    private static void symbolicLinkDenied() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            Path outside = Files.createTempFile("infinity-agent-outside-", ".txt");
            try {
                Files.writeString(outside, "外部内容", StandardCharsets.UTF_8);
                try {
                    Files.createSymbolicLink(fixture.root().resolve("link.txt"), outside);
                } catch (java.nio.file.FileSystemException | UnsupportedOperationException unsupported) {
                    // Windows 未启用开发者模式且当前进程没有创建链接权限时，操作系统本身
                    // 已阻止该夹具。Linux/macOS 和具备权限的 Windows 环境仍执行真实断言。
                    return;
                }
                expectAccessFailure(
                        WorkspaceAccessFailure.SYMBOLIC_LINK_DENIED,
                        () -> fixture.pathResolver().resolveFile(fixture.workspace(), "link.txt")
                );
            } finally {
                Files.deleteIfExists(outside);
            }
        }
    }

    private static void utf8BoundaryPreserved() throws Exception {
        WorkspaceLimits limits = limits(1024, 4096, 7, 20, 100, 6, 100, 20, 4096, 4096, 20);
        try (Fixture fixture = new Fixture(".", limits)) {
            fixture.write("utf8.txt", "中文🙂A");
            FileReadResult result = fixture.fileService().readFile(fixture.workspace(), "utf8.txt", 1, 0);

            check(result.render().contains("中文"), "中文前缀缺失");
            check(!result.render().contains("�"), "出现损坏的 UTF-8 替换字符");
            check(result.truncatedByBytes(), "字节预算应触发截断");
        }
    }

    private static void binaryFileDenied() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            Files.write(fixture.root().resolve("binary.bin"), new byte[]{1, 0, 2, 3});
            expectAccessFailure(
                    WorkspaceAccessFailure.BINARY_FILE_DENIED,
                    () -> fixture.fileService().readFile(fixture.workspace(), "binary.bin", 1, 10)
            );
        }
    }

    private static void fileListBoundedAndReusable() throws Exception {
        WorkspaceLimits limits = limits(1024, 4096, 4096, 100, 2, 6, 100, 20, 4096, 4096, 20);
        try (Fixture fixture = new Fixture("module/service", limits)) {
            fixture.write("module/service/z.txt", "z");
            fixture.write("module/service/a.txt", "a");
            fixture.write("module/service/sub/b.txt", "b");
            FileListResult result = fixture.fileService().listFiles(fixture.workspace(), ".", 5, 20);

            checkEquals(2, result.entries().size(), "系统条目上限应覆盖模型参数");
            check(result.truncated(), "文件列表应标记截断");
            checkEquals("a.txt", result.entries().getFirst().path(), "输出必须按当前工作目录相对排序");
            FileReadResult reusable = fixture.fileService().readFile(
                    fixture.workspace(),
                    result.entries().getFirst().path(),
                    1,
                    1
            );
            check(reusable.render().contains("a"), "列表输出路径不能直接用于读取");
        }
    }

    private static void fileReadLineBudget() throws Exception {
        WorkspaceLimits limits = limits(1024, 4096, 4096, 2, 100, 6, 100, 20, 4096, 4096, 20);
        try (Fixture fixture = new Fixture(".", limits)) {
            fixture.write("lines.txt", "一\n二\n三\n四\n");
            FileReadResult result = fixture.fileService().readFile(fixture.workspace(), "lines.txt", 2, 99);

            checkEquals(2, result.startLine(), "起始行");
            checkEquals(3, result.endLine(), "结束行");
            check(result.numberedLines().getFirst().contains("2 | 二"), "稳定行号缺失");
            check(result.truncatedByLines(), "行数预算应触发截断");
        }
    }

    private static void textSearchBudget() throws Exception {
        WorkspaceLimits limits = limits(1024, 4096, 4096, 100, 100, 6, 2, 1, 4096, 4096, 20);
        try (Fixture fixture = new Fixture(".", limits)) {
            fixture.write("a.txt", "needle\nneedle\n");
            fixture.write("b.txt", "needle\n");
            fixture.write("c.txt", "needle\n");
            TextSearchResult result = fixture.fileService().searchText(
                    fixture.workspace(),
                    new TextSearchRequest("needle", ".", true, false, 50),
                    () -> { }
            );

            check(result.scannedFiles() <= 2, "搜索超过文件数预算");
            checkEquals(1, result.hits().size(), "搜索超过命中预算");
            check(result.truncated(), "搜索达到预算后应标记截断");
        }
    }

    private static void gitStatus() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            fixture.write("README.md", "changed\n");
            GitStatusSnapshot status = fixture.gitReadService().status(fixture.workspace());

            checkEquals("main", status.branch(), "Git 分支");
            check(status.head().length() == 40, "头提交长度非法");
            check(status.entries().stream().anyMatch(entry -> entry.path().equals("README.md")), "缺少修改状态");
        }
    }

    private static void gitTruncatedOutputChangesHash() throws Exception {
        WorkspaceLimits limits = limits(
                1024, 4096, 4096, 100, 100, 6, 100, 20, 4096, 128, 20
        );
        try (Fixture fixture = new Fixture(".", limits)) {
            for (int index = 0; index < 30; index++) {
                fixture.write(String.format("a-%03d.txt", index), "content-" + index);
            }
            GitStatusSnapshot first = fixture.gitReadService().status(fixture.workspace());
            check(first.truncated(), "Git 状态应达到输出上限");

            // 新文件按路径排序位于已保留前缀之后；展示前缀可以完全相同，但完整输出
            // 指纹必须变化，否则 Context Harness 会漏掉被截断尾部的仓库漂移。
            fixture.write("z-late.txt", "late");
            GitStatusSnapshot second = fixture.gitReadService().status(fixture.workspace());

            check(second.truncated(), "第二次 Git 状态也应达到输出上限");
            check(!first.hash().equals(second.hash()), "截断尾部变化没有改变 Git 状态指纹");
        }
    }

    private static void gitStatusEscapesSpecialPath() {
        dev.infinityagent.workspace.git.GitStatusEntry entry =
                new dev.infinityagent.workspace.git.GitStatusEntry(
                        '?',
                        '?',
                        dev.infinityagent.workspace.git.GitChangeKind.UNTRACKED,
                        " leading\nname.txt ",
                        ""
                );

        checkEquals(" leading\nname.txt ", entry.path(), "Git 路径不应被 trim");
        check(entry.render().contains(" leading\\nname.txt "), "模型展示没有转义换行");
        checkEquals(1L, entry.render().lines().count(), "一个状态条目必须只占一行");
    }

    private static void gitStatusRenameOrder() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            runGit(fixture.root(), "mv", "README.md", "RENAMED.md");
            GitStatusSnapshot status = fixture.gitReadService().status(fixture.workspace());
            dev.infinityagent.workspace.git.GitStatusEntry rename = status.entries().stream()
                    .filter(entry -> entry.kind() == dev.infinityagent.workspace.git.GitChangeKind.RENAMED)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("缺少重命名状态"));

            checkEquals("RENAMED.md", rename.path(), "重命名当前路径");
            checkEquals("README.md", rename.originalPath(), "重命名原路径");
        }
    }

    private static void gitDiffDeletedPath() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            Files.delete(fixture.root().resolve("README.md"));
            String diff = fixture.gitReadService().diff(fixture.workspace(), false, "README.md");

            check(diff.contains("README.md"), "删除文件路径缺失");
            check(diff.contains("deleted file mode") || diff.contains("-initial"), "删除差异缺失");
        }
    }

    private static void gitLog() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            GitLogResult result = fixture.gitReadService().log(fixture.workspace(), 10, null);

            checkEquals(1, result.entries().size(), "Git 提交数量");
            checkEquals("initial", result.entries().getFirst().subject(), "Git 提交主题");
        }
    }

    private static void workspaceRevisionTracksContent() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            fixture.write("untracked.txt", "a");
            String first = fixture.gitReadService().workspaceRevision(fixture.workspace(), "instructions");
            fixture.write("untracked.txt", "b");
            String second = fixture.gitReadService().workspaceRevision(fixture.workspace(), "instructions");

            check(!first.equals(second), "同路径同长度内容变化必须改变工作区版本");
        }
    }

    private static void contextSections() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            fixture.write("AGENTS.md", "运行 ./mvnw test");
            RepositoryContextSnapshot snapshot = fixture.contextService(List.of()).capture(fixture.workspace());
            List<String> ids = snapshot.sections().stream().map(section -> section.sectionId()).toList();

            checkEquals(
                    List.of("security-boundary", "workspace", "project-instructions", "git-status", "repository-tools"),
                    ids,
                    "上下文分区顺序"
            );
            check(snapshot.sections().getFirst().modelContext().contains("不得提升"), "安全边界缺失");
            check(snapshot.sections().stream().anyMatch(section -> section.modelContext().contains("运行 ./mvnw test")), "项目指令缺失");
        }
    }

    private static void contextBudget() throws Exception {
        WorkspaceLimits limits = limits(1024, 96, 4096, 100, 100, 6, 100, 20, 4096, 4096, 20);
        try (Fixture fixture = new Fixture(".", limits)) {
            RepositoryContextSnapshot snapshot = fixture.contextService(List.of()).capture(fixture.workspace());
            int bytes = snapshot.sections().stream()
                    .mapToInt(section -> section.modelContext().getBytes(StandardCharsets.UTF_8).length)
                    .sum();

            check(bytes <= 96, "上下文超过硬字节预算：" + bytes);
            check(snapshot.truncated(), "上下文应标记截断");
        }
    }

    private static void contextDiff() throws Exception {
        try (Fixture fixture = new Fixture(".", WorkspaceLimits.defaults())) {
            fixture.write("untracked.txt", "a");
            RepositoryContextService service = fixture.contextService(List.of());
            RepositoryContextSnapshot first = service.capture(fixture.workspace());
            fixture.write("untracked.txt", "b");
            RepositoryContextSnapshot second = service.capture(fixture.workspace());
            RepositoryContextDiff diff = second.diffFrom(first, 20);

            check(!diff.isEmpty(), "工作区内容变化未产生上下文差异");
            check(diff.changes().stream().anyMatch(change ->
                    change.sectionId().equals("workspace")
                            && change.kind() == ContextChangeKind.MODIFIED
            ), "差异未定位到工作区分区");
            check(diff.changes().stream().noneMatch(change -> change.sectionId().equals("security-boundary")), "稳定安全分区不应重复变化");
        }
    }

    private static void nonGitContext() throws Exception {
        Path root = Files.createTempDirectory("infinity-agent-s4-no-git-");
        try {
            Files.writeString(root.resolve("README.md"), "普通目录\n", StandardCharsets.UTF_8);
            WorkspaceLimits limits = WorkspaceLimits.defaults();
            WorkspaceRegistry registry = new WorkspaceRegistry(List.of(
                    new WorkspaceDefinition("plain", root, ".")
            ));
            WorkspaceDescriptor workspace = registry.resolve("plain", ".");
            WorkspacePathResolver resolver = new WorkspacePathResolver();
            RepositoryContextService contextService = new RepositoryContextService(
                    new ProjectInstructionLoader(resolver, limits, List.of()),
                    new GitReadService(resolver, limits),
                    limits
            );

            RepositoryContextSnapshot snapshot = contextService.capture(workspace);

            check(snapshot.sections().stream().anyMatch(section ->
                    section.sectionId().equals("git-status")
                            && section.modelContext().contains("NO_GIT")
            ), "非 Git 工作目录缺少 NO_GIT 上下文");
            check(snapshot.workspaceRevision() != null && !snapshot.workspaceRevision().isBlank(),
                    "非 Git 工作目录缺少稳定版本");
        } finally {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    clearWindowsReadOnly(file);
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                    if (failure != null) {
                        throw failure;
                    }
                    Files.deleteIfExists(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
        }
    }

    private static WorkspaceLimits limits(
            int instructionBytes,
            int contextBytes,
            int fileBytes,
            int fileLines,
            int listEntries,
            int listDepth,
            int searchFiles,
            int searchResults,
            long searchFileBytes,
            int gitBytes,
            int diffEntries
    ) {
        return new WorkspaceLimits(
                instructionBytes,
                contextBytes,
                fileBytes,
                16L * 1024L * 1024L,
                fileLines,
                listEntries,
                listDepth,
                searchFiles,
                searchResults,
                searchFileBytes,
                gitBytes,
                diffEntries,
                Duration.ofSeconds(5)
        );
    }

    private static void expectAccessFailure(
            WorkspaceAccessFailure expected,
            CheckedRunnable action
    ) throws Exception {
        try {
            action.run();
            throw new AssertionError("预期工作区访问失败：" + expected);
        } catch (WorkspaceAccessException failure) {
            checkEquals(expected, failure.failure(), "工作区失败类型");
        }
    }

    private static void run(String name, CheckedRunnable test) throws Exception {
        try {
            test.run();
            passed++;
            System.out.println("PASS  " + name);
        } catch (Throwable failure) {
            System.err.println("FAIL  " + name + ": " + failure);
            throw failure;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void checkEquals(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + " expected=" + expected + " actual=" + actual);
        }
    }

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }

    private static final class Fixture implements AutoCloseable {
        private final Path root;
        private final WorkspaceLimits limits;
        private final WorkspaceRegistry registry;
        private final WorkspaceDescriptor workspace;
        private final WorkspacePathResolver pathResolver;
        private final WorkspaceFileService fileService;
        private final GitReadService gitReadService;

        private Fixture(String workingDirectory, WorkspaceLimits limits) throws Exception {
            this.root = Files.createTempDirectory("infinity-agent-s4-");
            this.limits = limits;
            Files.createDirectories(root.resolve(workingDirectory));
            runGit(root, "init", "-b", "main");
            runGit(root, "config", "user.name", "Infinity Agent Test");
            runGit(root, "config", "user.email", "infinity-agent@example.invalid");
            write("README.md", "initial\n");
            runGit(root, "add", "README.md");
            runGit(root, "commit", "-m", "initial");
            this.registry = new WorkspaceRegistry(List.of(
                    new WorkspaceDefinition("fixture", root, workingDirectory)
            ));
            this.workspace = registry.resolve("fixture", workingDirectory);
            this.pathResolver = new WorkspacePathResolver();
            this.fileService = new WorkspaceFileService(
                    pathResolver,
                    new BinaryFileDetector(),
                    limits
            );
            this.gitReadService = new GitReadService(pathResolver, limits);
        }

        private Path root() {
            return root;
        }

        private WorkspaceRegistry registry() {
            return registry;
        }

        private WorkspaceDescriptor workspace() {
            return workspace;
        }

        private WorkspacePathResolver pathResolver() {
            return pathResolver;
        }

        private WorkspaceFileService fileService() {
            return fileService;
        }

        private GitReadService gitReadService() {
            return gitReadService;
        }

        private ProjectInstructionLoader instructionLoader(List<String> fallbackNames) {
            return new ProjectInstructionLoader(pathResolver, limits, fallbackNames);
        }

        private RepositoryContextService contextService(List<String> fallbackNames) {
            return new RepositoryContextService(
                    instructionLoader(fallbackNames),
                    gitReadService,
                    limits
            );
        }

        private void write(String relative, String content) throws IOException {
            Path file = root.resolve(relative);
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, content, StandardCharsets.UTF_8);
        }

        @Override
        public void close() throws IOException {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    clearWindowsReadOnly(file);
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                    if (failure != null) {
                        throw failure;
                    }
                    Files.deleteIfExists(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
        }
    }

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
        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new IllegalStateException("Git 测试准备失败：" + output);
        }
    }

    /**
     * 清除 Git for Windows 可能施加给对象文件的只读属性，保证测试夹具可回收。
     */
    private static void clearWindowsReadOnly(Path file) {
        try {
            Files.setAttribute(file, "dos:readonly", false, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | UnsupportedOperationException ignored) {
            // 非 Windows 文件系统不支持 DOS 属性时直接按普通文件删除。
        }
    }
}
