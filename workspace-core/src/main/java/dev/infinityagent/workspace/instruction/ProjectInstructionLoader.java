
package dev.infinityagent.workspace.instruction;

import dev.infinityagent.workspace.config.WorkspaceLimits;
import dev.infinityagent.workspace.context.Utf8Text;
import dev.infinityagent.workspace.context.WorkspaceHashing;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import dev.infinityagent.workspace.path.WorkspaceAccessException;
import dev.infinityagent.workspace.path.WorkspaceAccessFailure;
import dev.infinityagent.workspace.path.WorkspacePathResolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 按项目根目录到当前工作目录的顺序发现并加载项目指令。
 *
 * <p>每一层目录只选择一个文件，优先级为 {@code AGENTS.override.md}、
 * {@code AGENTS.md}、配置的后备文件名。发现过程绝不越过当前工作区根目录。</p>
 */
public final class ProjectInstructionLoader {
    private static final String OVERRIDE_FILE = "AGENTS.override.md";
    private static final String DEFAULT_FILE = "AGENTS.md";

    private final WorkspacePathResolver pathResolver;
    private final WorkspaceLimits limits;
    private final List<String> candidateFileNames;

    /**
     * 创建项目指令加载器。
     *
     * @param pathResolver 工作区路径解析器
     * @param limits 工作区限制
     * @param fallbackFileNames 低于标准文件名优先级的后备文件名
     */
    public ProjectInstructionLoader(
            WorkspacePathResolver pathResolver,
            WorkspaceLimits limits,
            List<String> fallbackFileNames
    ) {
        this.pathResolver = Objects.requireNonNull(pathResolver, "pathResolver 不能为空");
        this.limits = Objects.requireNonNull(limits, "limits 不能为空");
        List<String> names = new ArrayList<>();
        names.add(OVERRIDE_FILE);
        names.add(DEFAULT_FILE);
        if (fallbackFileNames != null) {
            fallbackFileNames.stream()
                    .filter(Objects::nonNull)
                    .map(String::trim)
                    .filter(value -> !value.isEmpty())
                    .map(ProjectInstructionLoader::validateFallbackFileName)
                    .filter(value -> !names.contains(value))
                    .forEach(names::add);
        }
        this.candidateFileNames = List.copyOf(names);
    }

    /**
     * 校验后备指令配置只能是单个文件名，防止配置意外跨越层级目录。
     *
     * @param value 配置文件名
     * @return 已校验文件名
     */
    private static String validateFallbackFileName(String value) {
        Path path;
        try {
            path = Path.of(value);
        } catch (RuntimeException invalidPath) {
            throw new IllegalArgumentException("后备项目指令文件名非法：" + value, invalidPath);
        }
        if (path.isAbsolute() || path.getNameCount() != 1
                || ".".equals(value) || "..".equals(value)) {
            throw new IllegalArgumentException("后备项目指令必须是单个文件名：" + value);
        }
        return value;
    }

    /**
     * 从最近项目根目录到当前工作目录加载层级化项目指令。
     *
     * @param workspace 可信工作区描述
     * @return 有序项目指令集合
     */
    public ProjectInstructionSet load(WorkspaceDescriptor workspace) {
        Objects.requireNonNull(workspace, "workspace 不能为空");
        Path projectRoot = findProjectRoot(workspace);
        List<Path> directories = hierarchy(projectRoot, workspace.currentDirectory());
        List<ProjectInstructionDocument> documents = new ArrayList<>();
        int remaining = limits.maxProjectInstructionBytes();
        int loadedBytes = 0;
        for (Path directory : directories) {
            if (remaining == 0) {
                break;
            }
            Path selected = selectInstructionFile(workspace, directory);
            if (selected == null) {
                continue;
            }
            int probeBytes = remaining > Integer.MAX_VALUE - 4 ? Integer.MAX_VALUE : remaining + 4;
            byte[] bytes = readAtMost(selected, probeBytes);
            boolean truncated = bytes.length > remaining;
            String display = pathResolver.toRelativeDisplay(workspace, selected);
            String text = Utf8Text.decodePrefix(bytes, remaining, display);
            int used = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (!text.isBlank()) {
                documents.add(new ProjectInstructionDocument(
                        display,
                        text,
                        truncated,
                        WorkspaceHashing.sha256(text)
                ));
                remaining -= used;
                loadedBytes += used;
            }
        }
        if (documents.isEmpty()) {
            return ProjectInstructionSet.empty();
        }
        String canonical = documents.stream()
                .map(document -> document.path() + "=" + document.hash() + ":" + document.truncated())
                .collect(java.util.stream.Collectors.joining("\n"));
        return new ProjectInstructionSet(
                documents,
                loadedBytes,
                WorkspaceHashing.sha256(canonical)
        );
    }

    /**
     * 在工作区边界内查找距离当前目录最近的 Git 项目根；未找到时使用工作区根目录。
     */
    private static Path findProjectRoot(WorkspaceDescriptor workspace) {
        Path cursor = workspace.currentDirectory();
        while (cursor.startsWith(workspace.root())) {
            Path marker = cursor.resolve(".git");
            if (Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
                return cursor;
            }
            if (cursor.equals(workspace.root())) {
                break;
            }
            cursor = cursor.getParent();
        }
        return workspace.root();
    }

    /**
     * 生成项目根到当前工作目录的稳定目录顺序。
     */
    private static List<Path> hierarchy(Path root, Path current) {
        List<Path> values = new ArrayList<>();
        Path cursor = current;
        while (cursor != null && cursor.startsWith(root)) {
            values.add(cursor);
            if (cursor.equals(root)) {
                break;
            }
            cursor = cursor.getParent();
        }
        Collections.reverse(values);
        return values;
    }

    /**
     * 按本层优先级选择首个普通且不为符号链接的项目指令文件。
     */
    private Path selectInstructionFile(WorkspaceDescriptor workspace, Path directory) {
        for (String fileName : candidateFileNames) {
            Path candidate = directory.resolve(fileName).normalize();
            if (!candidate.startsWith(workspace.root())
                    || pathResolver.isDenied(workspace, candidate)) {
                continue;
            }
            if (Files.isSymbolicLink(candidate)) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.SYMBOLIC_LINK_DENIED,
                        "项目指令不能是符号链接：" + fileName
                );
            }
            if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try {
                Path real = candidate.toRealPath();
                if (!real.startsWith(workspace.root())) {
                    throw new WorkspaceAccessException(
                            WorkspaceAccessFailure.PATH_OUTSIDE_WORKSPACE,
                            "项目指令真实路径超出工作区"
                    );
                }
                return real;
            } catch (IOException failure) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.IO_ERROR,
                        "解析项目指令失败：" + failure.getClass().getSimpleName(),
                        failure
                );
            }
        }
        return null;
    }

    /**
     * 最多读取指定字节数，调用方会预留多字节字符边界空间。
     */
    private static byte[] readAtMost(Path path, int maximumBytes) {
        try (java.io.InputStream input = Files.newInputStream(path)) {
            return input.readNBytes(maximumBytes);
        } catch (IOException failure) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.IO_ERROR,
                    "读取项目指令失败：" + failure.getClass().getSimpleName(),
                    failure
            );
        }
    }
}
