package dev.infinityagent.workspace.file;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import dev.infinityagent.workspace.config.WorkspaceLimits;
import dev.infinityagent.workspace.context.Utf8Text;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import dev.infinityagent.workspace.model.WorkspaceFileEntry;
import dev.infinityagent.workspace.model.WorkspaceFileType;
import dev.infinityagent.workspace.path.WorkspaceAccessException;
import dev.infinityagent.workspace.path.WorkspaceAccessFailure;
import dev.infinityagent.workspace.path.WorkspacePathResolver;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 提供受工作区边界、二进制识别和结果预算保护的只读文件能力。
 */
public final class WorkspaceFileService {
    private static final int MAX_RENDERED_LINE_CHARACTERS = 500;
    private final WorkspacePathResolver pathResolver;
    private final BinaryFileDetector binaryFileDetector;
    private final WorkspaceLimits limits;

    /**
     * 创建工作区文件服务。
     *
     * @param pathResolver 安全路径解析器
     * @param binaryFileDetector 二进制文件识别器
     * @param limits 工作区硬限制
     */
    public WorkspaceFileService(
            WorkspacePathResolver pathResolver,
            BinaryFileDetector binaryFileDetector,
            WorkspaceLimits limits
    ) {
        this.pathResolver = Objects.requireNonNull(pathResolver, "pathResolver 不能为空");
        this.binaryFileDetector = Objects.requireNonNull(
                binaryFileDetector,
                "binaryFileDetector 不能为空"
        );
        this.limits = Objects.requireNonNull(limits, "limits 不能为空");
    }

    /**
     * 在指定目录下进行不跟随符号链接的有界文件遍历。
     *
     * @param workspace 工作区描述
     * @param path 相对于当前工作目录的目录
     * @param requestedDepth 模型请求的最大深度
     * @param requestedEntries 模型请求的最大条目数
     * @return 排序后的文件列表
     */
    public FileListResult listFiles(
            WorkspaceDescriptor workspace,
            String path,
            int requestedDepth,
            int requestedEntries
    ) {
        Path directory = pathResolver.resolveDirectory(workspace, path);
        int maxDepth = clamp(requestedDepth, 1, limits.maxListDepth());
        int maxEntries = clamp(requestedEntries, 1, limits.maxListEntries());
        List<WorkspaceFileEntry> entries = new ArrayList<>();
        AtomicBoolean truncated = new AtomicBoolean();
        try {
            Files.walkFileTree(directory, java.util.Set.of(), maxDepth, new SimpleFileVisitor<>() {
                /**
                 * 跳过敏感目录和符号链接，避免遍历越过工作区边界。
                 */
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    if (!dir.equals(directory) && pathResolver.isDenied(workspace, dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (!dir.equals(directory) && Files.isSymbolicLink(dir)) {
                        addEntry(dir, WorkspaceFileType.SYMBOLIC_LINK, 0L);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (!dir.equals(directory)) {
                        addEntry(dir, WorkspaceFileType.DIRECTORY, 0L);
                    }
                    return truncated.get() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }

                /**
                 * 收集普通文件或符号链接条目，并在达到预算后终止遍历。
                 */
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (pathResolver.isDenied(workspace, file)) {
                        return FileVisitResult.CONTINUE;
                    }
                    WorkspaceFileType type = Files.isSymbolicLink(file)
                            ? WorkspaceFileType.SYMBOLIC_LINK
                            : WorkspaceFileType.FILE;
                    addEntry(file, type, type == WorkspaceFileType.FILE ? attributes.size() : 0L);
                    return truncated.get() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }

                /**
                 * 在未达到预算时追加一个相对路径条目。
                 */
                private void addEntry(Path value, WorkspaceFileType type, long size) {
                    if (entries.size() >= maxEntries) {
                        truncated.set(true);
                        return;
                    }
                    entries.add(new WorkspaceFileEntry(
                            pathResolver.toToolRelativeDisplay(workspace, value),
                            type,
                            size
                    ));
                }
            });
        } catch (IOException failure) {
            throw ioFailure("列出工作区文件失败", failure);
        }
        entries.sort(Comparator.comparing(WorkspaceFileEntry::path));
        return new FileListResult(
                pathResolver.toToolRelativeDisplay(workspace, directory),
                entries,
                truncated.get()
        );
    }

    /**
     * 读取 UTF-8 文本文件的指定行范围，并为每行增加稳定行号。
     *
     * @param workspace 工作区描述
     * @param path 相对于当前工作目录的文件路径
     * @param requestedStartLine 起始行号
     * @param requestedEndLine 可选结束行号；非正数表示使用行数预算
     * @return 有界文本读取结果
     */
    public FileReadResult readFile(
            WorkspaceDescriptor workspace,
            String path,
            int requestedStartLine,
            int requestedEndLine
    ) {
        int startLine = Math.max(1, requestedStartLine);
        // 模型可以提交 Integer.MAX_VALUE 级别的起始行号；先提升到 long 计算，
        // 避免行窗口上界溢出为负数后改变原有范围语义。
        long calculatedEnd = (long) startLine + limits.maxFileReadLines() - 1L;
        int maximumEnd = (int) Math.min(Integer.MAX_VALUE, calculatedEnd);
        int endLine = requestedEndLine < startLine
                ? maximumEnd
                : Math.min(requestedEndLine, maximumEnd);
        try (WorkspacePathResolver.OpenedWorkspaceFile opened =
                     pathResolver.openFile(workspace, path)) {
            String displayPath = pathResolver.toToolRelativeDisplay(workspace, opened.path());
            return readLineWindow(
                    new BufferedInputStream(opened.input()),
                    displayPath,
                    startLine,
                    endLine,
                    limits.maxFileReadBytes(),
                    limits.maxFileScanBytes()
            );
        } catch (IOException failure) {
            throw ioFailure("读取工作区文件失败", failure);
        }
    }

    /**
     * 在工作区目录内搜索 UTF-8 文本，并返回带文件和行号的有界命中结果。
     *
     * @param workspace 工作区描述
     * @param request 搜索请求
     * @param cancellationCheck 每处理文件前执行的取消检查
     * @return 文本搜索结果
     */
    public TextSearchResult searchText(
            WorkspaceDescriptor workspace,
            TextSearchRequest request,
            Runnable cancellationCheck
    ) {
        Objects.requireNonNull(request, "request 不能为空");
        Objects.requireNonNull(cancellationCheck, "cancellationCheck 不能为空");
        Path base = pathResolver.resolveDirectory(workspace, request.path());
        int maxResults = Math.min(request.maxResults(), limits.maxSearchResults());
        Pattern pattern = compilePattern(request);
        List<TextSearchHit> hits = new ArrayList<>();
        AtomicInteger scannedFiles = new AtomicInteger();
        AtomicBoolean truncated = new AtomicBoolean();
        try {
            Files.walkFileTree(base, new SimpleFileVisitor<>() {
                /**
                 * 跳过敏感目录和符号链接，保持搜索边界与单文件读取一致。
                 */
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    cancellationCheck.run();
                    if ((!dir.equals(base) && pathResolver.isDenied(workspace, dir))
                            || (!dir.equals(base) && Files.isSymbolicLink(dir))) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return truncated.get() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }

                /**
                 * 对满足大小和文本格式限制的普通文件逐行匹配。
                 */
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    cancellationCheck.run();
                    if (truncated.get()) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (scannedFiles.get() >= limits.maxSearchFiles()) {
                        truncated.set(true);
                        return FileVisitResult.TERMINATE;
                    }
                    if (!attributes.isRegularFile() || pathResolver.isDenied(workspace, file)) {
                        return FileVisitResult.CONTINUE;
                    }
                    // 文件数量预算限制遍历成本，而不是只限制最终被判定为文本的文件。
                    // 否则一个包含大量二进制或超大文件的仓库仍然可以触发无界扫描。
                    scannedFiles.incrementAndGet();
                    if (attributes.size() > limits.maxSearchFileBytes()) {
                        return FileVisitResult.CONTINUE;
                    }
                    byte[] bytes = readSearchFile(workspace, file);
                    if (bytes == null) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (binaryFileDetector.isBinary(bytes)) {
                        return FileVisitResult.CONTINUE;
                    }
                    searchFile(
                            workspace,
                            file,
                            bytes,
                            pattern,
                            hits,
                            maxResults,
                            truncated,
                            cancellationCheck
                    );
                    return truncated.get() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException failure) {
            throw ioFailure("搜索工作区文本失败", failure);
        }
        return new TextSearchResult(hits, scannedFiles.get(), truncated.get());
    }

    /**
     * 在单个 UTF-8 文件中逐行匹配，并在达到结果上限时设置截断标记。
     */
    private void searchFile(
            WorkspaceDescriptor workspace,
            Path file,
            byte[] bytes,
            Pattern pattern,
            List<TextSearchHit> hits,
            int maxResults,
            AtomicBoolean truncated,
            Runnable cancellationCheck
    ) {
        try (BufferedReader reader = new BufferedReader(new java.io.InputStreamReader(
                new java.io.ByteArrayInputStream(bytes),
                StandardCharsets.UTF_8
        ))) {
            int lineNumber = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                cancellationCheck.run();
                lineNumber++;
                if (!pattern.matcher(line).find()) {
                    continue;
                }
                if (hits.size() >= maxResults) {
                    truncated.set(true);
                    return;
                }
                hits.add(new TextSearchHit(
                        pathResolver.toToolRelativeDisplay(workspace, file),
                        lineNumber,
                        boundLine(line)
                ));
            }
        } catch (IOException failure) {
            throw ioFailure("读取搜索文件失败", failure);
        }
    }

    /**
     * 按大小上限读取文件前缀，并统一转换输入输出异常。
     */
    private byte[] readSearchFile(WorkspaceDescriptor workspace, Path file) {
        int maximum = limits.maxSearchFileBytes() >= Integer.MAX_VALUE - 1L
                ? Integer.MAX_VALUE - 1
                : Math.toIntExact(limits.maxSearchFileBytes());
        try (WorkspacePathResolver.OpenedWorkspaceFile opened =
                     pathResolver.openDiscoveredFile(workspace, file)) {
            byte[] bytes = opened.input().readNBytes(maximum + 1);
            return bytes.length > maximum ? null : bytes;
        } catch (IOException failure) {
            throw ioFailure("读取文件字节失败", failure);
        }
    }

    /**
     * 根据大小写和正则选项编译线性时间搜索表达式。
     *
     * <p>模型提供的表达式使用 RE2/J，而不是可能发生灾难性回溯的 JDK 正则引擎。
     * 不支持反向引用和环视等非 RE2 语法时返回参数错误，避免单行匹配长期占用 CPU。</p>
     */
    private static Pattern compilePattern(TextSearchRequest request) {
        String expression = request.regularExpression()
                ? request.query()
                : Pattern.quote(request.query());
        int flags = request.caseSensitive() ? 0 : Pattern.CASE_INSENSITIVE;
        try {
            return Pattern.compile(expression, flags);
        } catch (PatternSyntaxException invalidPattern) {
            throw new IllegalArgumentException("正则表达式非法：" + invalidPattern.getDescription());
        }
    }

    /**
     * 在扫描预算内从文件开头定位目标行，并只把请求窗口计入输出字节预算。
     *
     * <p>旧实现先截取文件头部再解析行号，无法读取大文件后部。这里流式扫描行边界，
     * 因而可以读取超过单次输出预算之后的行，同时仍受独立扫描字节上限保护。</p>
     */
    private static FileReadResult readLineWindow(
            java.io.InputStream input,
            String displayPath,
            int startLine,
            int endLine,
            int outputByteBudget,
            long scanByteBudget
    ) throws IOException {
        List<String> lines = new ArrayList<>();
        ByteArrayOutputStream lineBytes = new ByteArrayOutputStream();
        long scannedBytes = 0L;
        int lineNumber = 0;
        int actualEnd = startLine - 1;
        int outputBytes = 0;
        boolean truncatedByBytes = false;
        boolean truncatedByLines = false;
        boolean truncatedByScan = false;
        while (true) {
            if (scannedBytes >= scanByteBudget) {
                truncatedByScan = input.read() >= 0;
                break;
            }
            int value = input.read();
            if (value < 0) {
                if (lineBytes.size() > 0) {
                    lineNumber++;
                    LineAppendResult append = appendRequestedLine(
                            lineBytes,
                            lineNumber,
                            startLine,
                            endLine,
                            lines,
                            outputByteBudget - outputBytes,
                            displayPath
                    );
                    outputBytes += append.bytes();
                    actualEnd = append.appended() ? lineNumber : actualEnd;
                    truncatedByBytes = append.truncated();
                    truncatedByLines = append.afterRequestedRange();
                }
                break;
            }
            scannedBytes++;
            if (value == 0) {
                throw new WorkspaceAccessException(
                        WorkspaceAccessFailure.BINARY_FILE_DENIED,
                        "不允许把二进制文件注入模型上下文"
                );
            }
            if (value != '\n') {
                lineBytes.write(value);
                continue;
            }
            lineNumber++;
            LineAppendResult append = appendRequestedLine(
                    lineBytes,
                    lineNumber,
                    startLine,
                    endLine,
                    lines,
                    outputByteBudget - outputBytes,
                    displayPath
            );
            lineBytes.reset();
            outputBytes += append.bytes();
            actualEnd = append.appended() ? lineNumber : actualEnd;
            if (append.truncated()) {
                truncatedByBytes = true;
                break;
            }
            if (append.afterRequestedRange()) {
                truncatedByLines = true;
                break;
            }
        }
        return new FileReadResult(
                displayPath,
                startLine,
                actualEnd,
                lines,
                truncatedByBytes,
                truncatedByLines,
                truncatedByScan
        );
    }

    /**
     * 严格解码一行，并在该行位于请求窗口时按剩余输出预算追加。
     */
    private static LineAppendResult appendRequestedLine(
            ByteArrayOutputStream lineBytes,
            int lineNumber,
            int startLine,
            int endLine,
            List<String> lines,
            int remainingBytes,
            String displayPath
    ) {
        byte[] raw = lineBytes.toByteArray();
        int length = raw.length;
        if (length > 0 && raw[length - 1] == '\r') {
            length--;
        }
        String line = Utf8Text.decodeStrict(
                java.util.Arrays.copyOf(raw, length),
                displayPath
        );
        if (lineNumber < startLine) {
            return new LineAppendResult(false, false, false, 0);
        }
        if (lineNumber > endLine) {
            return new LineAppendResult(false, false, true, 0);
        }
        String visibleLine = boundLine(line);
        if (remainingBytes < 1 && !visibleLine.isEmpty()) {
            return new LineAppendResult(false, true, false, 0);
        }
        Utf8Text.BoundedText bounded = visibleLine.isEmpty()
                ? new Utf8Text.BoundedText("", 0, false)
                : Utf8Text.bound(visibleLine, remainingBytes);
        lines.add(String.format("%6d | %s", lineNumber, bounded.text()));
        return new LineAppendResult(true, bounded.truncated(), false, bounded.byteLength());
    }

    /**
     * 保存单行追加对输出预算和行范围的影响。
     */
    private record LineAppendResult(
            boolean appended,
            boolean truncated,
            boolean afterRequestedRange,
            int bytes
    ) {
    }

    /**
     * 对工具请求的数值进行上下限裁剪，防止模型绕过系统预算。
     */
    private static int clamp(int value, int minimum, int maximum) {
        if (value < minimum) {
            return minimum;
        }
        return Math.min(value, maximum);
    }

    /**
     * 限制单行输出长度，避免压缩代码或生成文件占满上下文。
     */
    private static String boundLine(String line) {
        String normalized = line.replace('\t', ' ');
        return normalized.length() <= MAX_RENDERED_LINE_CHARACTERS
                ? normalized
                : normalized.substring(0, MAX_RENDERED_LINE_CHARACTERS) + "…";
    }

    /**
     * 创建不暴露绝对路径的稳定输入输出失败。
     */
    private static WorkspaceAccessException ioFailure(String message, IOException failure) {
        return new WorkspaceAccessException(
                WorkspaceAccessFailure.IO_ERROR,
                message + "：" + failure.getClass().getSimpleName(),
                failure
        );
    }
}
