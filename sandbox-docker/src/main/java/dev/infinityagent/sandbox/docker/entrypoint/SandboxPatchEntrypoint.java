package dev.infinityagent.sandbox.docker.entrypoint;

import dev.infinityagent.execution.patch.PatchChangeKind;
import dev.infinityagent.execution.patch.PatchFileMutation;
import dev.infinityagent.sandbox.docker.protocol.PatchMutationCodec;

import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 运行在 Docker 容器内的固定补丁入口。
 *
 * <p>该入口不接收命令字符串，只从 stdin 解码确定文件变化。退出码 20 表示所有写入前的
 * 预校验失败；退出码 21 表示写入阶段失败，此时调用方必须将结果视为 UNKNOWN。</p>
 */
public final class SandboxPatchEntrypoint {
    private static final int PRECONDITION_FAILED = 20;
    private static final int APPLY_OUTCOME_UNKNOWN = 21;
    private static final Set<String> DENIED_PATH_SEGMENTS = Set.of(
            ".git", ".ssh", ".aws", ".kube", ".gnupg", ".infinity-agent"
    );

    /** 禁止实例化固定命令入口。 */
    private SandboxPatchEntrypoint() {
    }

    /**
     * 解码、预校验并应用补丁。
     *
     * @param arguments 不接受命令行参数
     */
    public static void main(String[] arguments) {
        PrintWriter protocolOut = new PrintWriter(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        PrintWriter protocolError = new PrintWriter(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8);
        List<ResolvedMutation> resolved;
        try (FileInputStream input = new FileInputStream(FileDescriptor.in)) {
            Path root = Path.of(".").toRealPath();
            List<PatchFileMutation> mutations = PatchMutationCodec.read(input);
            resolved = preflight(root, mutations);
        } catch (RuntimeException | IOException preconditionFailure) {
            // 协议只输出稳定错误类型，绝不回显文件正文、补丁或宿主机路径。
            protocolError.println("INFINITY_PATCH_ERROR:PRECONDITION_FAILED");
            java.lang.System.exit(PRECONDITION_FAILED);
            return;
        }

        try {
            for (int index = 0; index < resolved.size(); index++) {
                apply(resolved.get(index));
                protocolOut.println("INFINITY_APPLIED:" + index);
            }
        } catch (RuntimeException | IOException applyFailure) {
            // 写入已经开始后不能把失败降级成普通可重试错误，否则可能重复副作用。
            protocolError.println("INFINITY_PATCH_ERROR:OUTCOME_UNKNOWN");
            java.lang.System.exit(APPLY_OUTCOME_UNKNOWN);
        }
    }

    /**
     * 在任何写入前解析全部路径并复核原文件内容哈希。
     */
    private static List<ResolvedMutation> preflight(
            Path root,
            List<PatchFileMutation> mutations
    ) throws IOException {
        List<ResolvedMutation> resolved = new ArrayList<>(mutations.size());
        for (PatchFileMutation mutation : mutations) {
            Path source = resolve(root, mutation.path());
            Path destination = mutation.destinationPath() == null
                    ? null
                    : resolve(root, mutation.destinationPath());
            if (mutation.kind() == PatchChangeKind.ADD) {
                if (Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("新增目标已经存在");
                }
            } else {
                if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("补丁源文件不存在");
                }
                String current = Files.readString(source, StandardCharsets.UTF_8);
                if (!sha256(current).equals(mutation.expectedOriginalSha256())
                        || !current.equals(mutation.originalContent())) {
                    throw new IOException("补丁源文件已经变化");
                }
            }
            if (destination != null && Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("移动目标已经存在");
            }
            resolved.add(new ResolvedMutation(mutation, source, destination));
        }
        return List.copyOf(resolved);
    }

    /**
     * 应用单个已经预校验的变化。
     */
    private static void apply(ResolvedMutation resolved) throws IOException {
        PatchFileMutation mutation = resolved.mutation();
        // 预校验后仍可能有外部进程修改工作区，因此每次实际写入前再次核对目标条件。
        verifyImmediatelyBeforeWrite(resolved);
        switch (mutation.kind()) {
            case ADD, UPDATE -> writeAtomically(resolved.source(), mutation.replacementContent());
            case DELETE -> Files.delete(resolved.source());
            case MOVE -> {
                writeAtomically(resolved.destination(), mutation.replacementContent());
                Files.delete(resolved.source());
            }
        }
    }

    /**
     * 在单个变化真正提交前再次核对原文件哈希或新增目标不存在。
     */
    private static void verifyImmediatelyBeforeWrite(ResolvedMutation resolved) throws IOException {
        PatchFileMutation mutation = resolved.mutation();
        if (mutation.kind() == PatchChangeKind.ADD) {
            if (Files.exists(resolved.source(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("新增目标在提交前出现");
            }
            return;
        }
        String current = Files.readString(resolved.source(), StandardCharsets.UTF_8);
        if (!sha256(current).equals(mutation.expectedOriginalSha256())
                || !current.equals(mutation.originalContent())) {
            throw new IOException("补丁源文件在提交前变化");
        }
        if (resolved.destination() != null
                && Files.exists(resolved.destination(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("移动目标在提交前出现");
        }
    }

    /**
     * 在目标目录创建临时文件并使用原子移动替换，文件系统不支持时退化为同目录替换。
     */
    private static void writeAtomically(Path target, String content) throws IOException {
        Path parent = target.getParent();
        if (parent == null) {
            throw new IOException("补丁目标没有父目录");
        }
        Files.createDirectories(parent);
        rejectSymbolicSegments(parent, target);
        Path temporary = Files.createTempFile(parent, ".infinity-patch-", ".tmp");
        try {
            Files.writeString(
                    temporary,
                    content,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
            );
            try {
                Files.move(
                        temporary,
                        target,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                );
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * 解析容器工作目录内的相对路径并拒绝符号链接逃逸。
     */
    private static Path resolve(Path root, String value) throws IOException {
        Path relative = Path.of(value);
        if (relative.isAbsolute()) {
            throw new IOException("补丁路径不是相对路径");
        }
        for (Path segment : relative) {
            if ("..".equals(segment.toString())) {
                throw new IOException("补丁路径包含父目录跳转");
            }
            if (DENIED_PATH_SEGMENTS.contains(segment.toString().toLowerCase(Locale.ROOT))) {
                throw new IOException("补丁路径命中敏感目录");
            }
        }
        Path candidate = root.resolve(relative).normalize();
        if (!candidate.startsWith(root)) {
            throw new IOException("补丁路径越界");
        }
        rejectSymbolicSegments(root, candidate);
        return candidate;
    }

    /**
     * 检查所有已经存在的路径段均不是符号链接。
     */
    private static void rejectSymbolicSegments(Path root, Path candidate) throws IOException {
        Path cursor = root;
        for (Path segment : root.relativize(candidate)) {
            cursor = cursor.resolve(segment);
            if (Files.isSymbolicLink(cursor)) {
                throw new IOException("补丁路径经过符号链接");
            }
            if (!Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                break;
            }
        }
    }

    /** 计算 UTF-8 内容 SHA-256。 */
    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK 缺少 SHA-256", impossible);
        }
    }

    /**
     * 保存完成二次路径和哈希校验的文件变化。
     */
    private record ResolvedMutation(
            PatchFileMutation mutation,
            Path source,
            Path destination
    ) {
    }
}
