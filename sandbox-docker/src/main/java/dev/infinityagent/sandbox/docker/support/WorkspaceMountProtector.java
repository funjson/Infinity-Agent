package dev.infinityagent.sandbox.docker.support;

import dev.infinityagent.execution.ExecutionGatewayException;
import dev.infinityagent.execution.model.ExecutionFailureKind;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 在有界准入扫描内为可写 Workspace 建立 Git 元数据和 Secret 遮蔽清单。
 *
 * <p>容器挂载整个 Workspace，因此不能只检查当前工作目录。扫描一旦超过条目、深度、保护路径
 * 或总截止时间预算就失败关闭，绝不以“跳过余下目录”的方式放行未检查内容。该准入机制避免
 * 每次执行对恶意大仓库做无界递归，同时保持敏感保护的不变量。</p>
 */
public final class WorkspaceMountProtector {
    private static final Set<String> DENIED_DIRECTORIES = Set.of(
            ".ssh", ".aws", ".kube", ".gnupg", ".infinity-agent"
    );
    private static final Set<String> DENIED_FILES = Set.of(
            "id_rsa", "id_ed25519", "credentials", "credentials.json",
            "service-account.json"
    );

    private final int maximumVisitedEntries;
    private final int maximumDepth;
    private final int maximumProtectedPaths;

    /**
     * 创建部署方给定预算的保护器。
     *
     * @param maximumVisitedEntries 单次扫描最多访问的目录和文件总数
     * @param maximumDepth 最大目录深度
     * @param maximumProtectedPaths 最多生成的保护挂载数
     */
    public WorkspaceMountProtector(
            int maximumVisitedEntries,
            int maximumDepth,
            int maximumProtectedPaths
    ) {
        if (maximumVisitedEntries < 1 || maximumDepth < 1 || maximumProtectedPaths < 1) {
            throw new IllegalArgumentException("工作区保护预算必须为正数");
        }
        this.maximumVisitedEntries = maximumVisitedEntries;
        this.maximumDepth = maximumDepth;
        this.maximumProtectedPaths = maximumProtectedPaths;
    }

    /**
     * 扫描保护清单并向 Docker 参数追加覆盖挂载。
     *
     * @param command Docker 参数列表
     * @param workspaceRoot 可信工作区根目录
     * @param deadlineNanos 整次执行共享的单调时钟截止时间
     * @return 命令完成后需要删除的空白占位文件
     */
    public List<Path> protect(List<String> command, Path workspaceRoot, long deadlineNanos) {
        List<Path> temporaryFiles = new ArrayList<>();
        ScanBudget budget = new ScanBudget(deadlineNanos);
        Path[] emptyFile = {null};
        try {
            Files.walkFileTree(workspaceRoot, Set.of(), maximumDepth, new SimpleFileVisitor<>() {
                /** 对目录执行预算检查，并在命中固定保护清单时停止深入。 */
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
                        throws IOException {
                    budget.visit();
                    if (directory.equals(workspaceRoot)) {
                        return FileVisitResult.CONTINUE;
                    }
                    String name = directory.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (".git".equals(name)) {
                        budget.protect();
                        addReadOnlyBind(command, directory, containerPath(workspaceRoot, directory));
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (DENIED_DIRECTORIES.contains(name)) {
                        budget.protect();
                        addEmptyDirectoryMask(command, containerPath(workspaceRoot, directory));
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                /** 对文件执行预算检查，并使用同一个空文件遮蔽所有凭证类路径。 */
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    budget.visit();
                    if (attributes.isDirectory()) {
                        // walkFileTree 会把达到 maxDepth 的目录交给 visitFile；若继续放行，
                        // 该目录下的敏感路径将没有被检查，因此这里必须失败关闭。
                        throw new ProtectionBudgetException(
                                "WORKSPACE_PROTECTION_DEPTH_EXCEEDED",
                                "工作区目录深度超过保护准入预算"
                        );
                    }
                    String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (".git".equals(name)) {
                        budget.protect();
                        addReadOnlyBind(command, file, containerPath(workspaceRoot, file));
                    } else if (deniedFile(name)) {
                        budget.protect();
                        if (emptyFile[0] == null) {
                            emptyFile[0] = createEmptyMask();
                            temporaryFiles.add(emptyFile[0]);
                        }
                        addReadOnlyBind(command, emptyFile[0], containerPath(workspaceRoot, file));
                    }
                    return FileVisitResult.CONTINUE;
                }

                /** 深度或权限等扫描失败必须阻断准入，不能继续未完整保护的挂载。 */
                @Override
                public FileVisitResult visitFileFailed(Path file, IOException failure) throws IOException {
                    throw failure;
                }
            });
            return List.copyOf(temporaryFiles);
        } catch (ProtectionBudgetException exhausted) {
            temporaryFiles.forEach(WorkspaceMountProtector::deleteQuietly);
            throw new ExecutionGatewayException(
                    ExecutionFailureKind.SANDBOX_DENIED,
                    exhausted.failureCode,
                    exhausted.getMessage(),
                    exhausted
            );
        } catch (IOException failure) {
            temporaryFiles.forEach(WorkspaceMountProtector::deleteQuietly);
            throw new ExecutionGatewayException(
                    ExecutionFailureKind.SANDBOX_DENIED,
                    "WORKSPACE_PROTECTION_FAILED",
                    "无法完整建立工作区敏感路径保护",
                    failure
            );
        }
    }

    /** 创建所有敏感文件共享的只读空白遮蔽物。 */
    private static Path createEmptyMask() throws IOException {
        Path placeholder = Files.createTempFile("infinity-masked-", ".empty");
        Files.writeString(placeholder, "", StandardCharsets.UTF_8);
        return placeholder;
    }

    /** 判断文件名是否属于凭证、私钥或真实环境配置。 */
    private static boolean deniedFile(String name) {
        return DENIED_FILES.contains(name)
                || name.endsWith(".pem")
                || name.endsWith(".key")
                || ".env".equals(name)
                || (name.startsWith(".env.")
                && !name.equals(".env.example")
                && !name.equals(".env.sample")
                && !name.equals(".env.template"));
    }

    /** 为 Git 元数据或空白文件添加同源只读覆盖。 */
    private static void addReadOnlyBind(List<String> command, Path source, String destination) {
        command.add("--volume");
        command.add(source.toAbsolutePath() + ":" + destination + ":ro");
    }

    /** 使用空只读 tmpfs 隐藏敏感目录。 */
    private static void addEmptyDirectoryMask(List<String> command, String destination) {
        command.add("--tmpfs");
        command.add(destination + ":ro,noexec,nosuid,size=4096");
    }

    /** 转换为容器内 Workspace 路径。 */
    private static String containerPath(Path root, Path path) {
        return "/workspace/" + root.relativize(path).toString().replace('\\', '/');
    }

    /** 删除临时空白占位文件。 */
    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时文件路径和内容均不进入日志，Worker 外层清理会继续处理。
        }
    }

    /** 保存单次准入扫描的条目、保护路径和截止时间预算。 */
    private final class ScanBudget {
        private final long deadlineNanos;
        private int visitedEntries;
        private int protectedPaths;

        /** 创建与整次执行共享截止时间的预算。 */
        private ScanBudget(long deadlineNanos) {
            this.deadlineNanos = deadlineNanos;
        }

        /** 访问每个目录或文件前扣减条目预算并检查截止时间。 */
        private void visit() throws ProtectionBudgetException {
            if (System.nanoTime() >= deadlineNanos) {
                throw new ProtectionBudgetException(
                        "WORKSPACE_PROTECTION_DEADLINE_EXCEEDED",
                        "工作区保护扫描超过执行总截止时间"
                );
            }
            visitedEntries++;
            if (visitedEntries > maximumVisitedEntries) {
                throw new ProtectionBudgetException(
                        "WORKSPACE_PROTECTION_ENTRY_BUDGET_EXCEEDED",
                        "工作区条目数量超过保护准入预算"
                );
            }
        }

        /** 添加保护挂载前扣减路径预算。 */
        private void protect() throws ProtectionBudgetException {
            protectedPaths++;
            if (protectedPaths > maximumProtectedPaths) {
                throw new ProtectionBudgetException(
                        "WORKSPACE_PROTECTION_PATH_BUDGET_EXCEEDED",
                        "敏感路径数量超过保护挂载预算"
                );
            }
        }
    }

    /** 携带稳定失败码的准入预算耗尽异常。 */
    private static final class ProtectionBudgetException extends IOException {
        private final String failureCode;

        /** 创建不会暴露宿主路径的预算异常。 */
        private ProtectionBudgetException(String failureCode, String message) {
            super(message);
            this.failureCode = failureCode;
        }
    }
}
