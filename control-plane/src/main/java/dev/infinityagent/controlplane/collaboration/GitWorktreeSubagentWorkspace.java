package dev.infinityagent.controlplane.collaboration;

import dev.infinityagent.collaboration.SubagentWorkspace;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.workspace.model.WorkspaceDefinition;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import dev.infinityagent.workspace.model.WorkspaceRegistry;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 使用固定 Git 参数为子代理创建独立可写 Worktree。
 *
 * <p>该实现是 Infinity 工程适配。模型不能选择绝对目录、Git 参数或基线提交；父工作区
 * 的当前 HEAD 是唯一基线，目标路径只由配置根和 childThreadId 推导。</p>
 */
public final class GitWorktreeSubagentWorkspace implements SubagentWorkspace {
    private static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(30);
    private final WorkspaceRegistry registry;
    private final Path worktreeRoot;
    private final java.util.concurrent.ConcurrentMap<String, ProvisionedWorktree> provisions =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 创建 Worktree 供应器并固定管理根目录。
     */
    public GitWorktreeSubagentWorkspace(WorkspaceRegistry registry, Path worktreeRoot) {
        this.registry = Objects.requireNonNull(registry, "registry 不能为空");
        this.worktreeRoot = Objects.requireNonNull(worktreeRoot, "worktreeRoot 不能为空")
                .toAbsolutePath()
                .normalize();
    }

    /**
     * 从父工作区当前 HEAD 创建 detached Worktree 并登记逻辑工作区。
     */
    @Override
    public WorkspaceRef provision(WorkspaceRef parentWorkspace, UUID childThreadId) {
        WorkspaceDescriptor parent = registry.resolve(
                parentWorkspace.workspaceId(),
                parentWorkspace.workingDirectory()
        );
        String workspaceId = "subagent-" + childThreadId;
        Path target = worktreeRoot.resolve(childThreadId.toString()).normalize();
        if (!target.startsWith(worktreeRoot)) {
            throw new IllegalStateException("子代理 Worktree 路径超出管理根");
        }
        try {
            Files.createDirectories(worktreeRoot);
            runGit(parent.root(), "worktree", "add", "--detach", target.toString(), "HEAD");
            WorkspaceDefinition definition = new WorkspaceDefinition(workspaceId, target, ".");
            registry.registerEphemeral(definition);
            provisions.put(workspaceId, new ProvisionedWorktree(parent.root(), target));
            return new WorkspaceRef(workspaceId, ".");
        } catch (IOException failure) {
            throw new IllegalStateException("创建子代理 Worktree 失败", failure);
        }
    }

    /**
     * 依据持久化节点标识重新登记已经存在的 Worktree。
     *
     * <p>恢复路径只能由受信任根目录和子 Thread 标识推导，不能采用数据库中的绝对
     * 路径。这样即使持久化数据被污染，也不能把任意宿主机目录注册为工作区。</p>
     */
    @Override
    public void restore(dev.infinityagent.collaboration.SubagentNode node) {
        Objects.requireNonNull(node, "node 不能为空");
        String expectedWorkspaceId = "subagent-" + node.threadId();
        if (!expectedWorkspaceId.equals(node.workspaceRef().workspaceId())
                || !".".equals(node.workspaceRef().workingDirectory())) {
            throw new IllegalStateException("子代理工作区标识不符合受信任推导规则");
        }
        try {
            Path trustedRoot = worktreeRoot.toRealPath();
            Path target = trustedRoot.resolve(node.threadId().toString()).normalize();
            if (!target.startsWith(trustedRoot)
                    || Files.isSymbolicLink(target)
                    || !Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("持久化子代理的 Worktree 不存在或不可信");
            }
            Path realTarget = target.toRealPath();
            if (!realTarget.startsWith(trustedRoot)) {
                throw new IllegalStateException("持久化子代理的 Worktree 超出管理根目录");
            }
            registry.registerEphemeral(new WorkspaceDefinition(
                    expectedWorkspaceId,
                    realTarget,
                    "."
            ));
        } catch (IOException failure) {
            throw new IllegalStateException("恢复子代理 Worktree 注册失败", failure);
        }
    }

    /**
     * 仅在创建流程失败且 Thread 尚未运行时清理临时登记和目录。
     */
    @Override
    public void releaseFailedProvision(WorkspaceRef workspaceRef) {
        ProvisionedWorktree provisioned = provisions.remove(workspaceRef.workspaceId());
        if (provisioned != null) {
            try {
                runGit(
                        provisioned.repositoryRoot(),
                        "worktree",
                        "remove",
                        "--force",
                        provisioned.worktreeRoot().toString()
                );
            } catch (IOException | IllegalStateException failure) {
                // 不使用递归文件删除兜底。Git 元数据可能仍引用该目录，应由运维清理并告警。
                throw new IllegalStateException("回收失败的子代理 Worktree 失败", failure);
            }
        }
        registry.unregisterEphemeral(workspaceRef.workspaceId());
    }

    /**
     * 执行固定 Git 参数并限制等待时间和错误输出大小。
     */
    private static void runGit(Path repository, String... arguments) throws IOException {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.add("-c");
        command.add("credential.interactive=never");
        command.addAll(java.util.List.of(arguments));
        Process process = new ProcessBuilder(command)
                .directory(repository.toFile())
                .redirectErrorStream(true)
                .start();
        byte[] output = process.getInputStream().readNBytes(8192);
        try {
            if (!process.waitFor(COMMAND_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("Git Worktree 命令超时");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IllegalStateException("Git Worktree 命令被中断", interrupted);
        }
        if (process.exitValue() != 0) {
            throw new IllegalStateException(
                    "Git Worktree 命令失败："
                            + new String(output, StandardCharsets.UTF_8).strip()
            );
        }
    }

    /**
     * 保存失败补偿所需的父仓库和 Worktree 真实路径。
     */
    private record ProvisionedWorktree(Path repositoryRoot, Path worktreeRoot) {
        /**
         * 校验补偿路径。
         */
        private ProvisionedWorktree {
            if (repositoryRoot == null || worktreeRoot == null) {
                throw new IllegalArgumentException("Worktree 补偿路径不能为空");
            }
        }
    }
}
