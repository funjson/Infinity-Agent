package dev.infinityagent.tools.execution.patch;

import dev.infinityagent.execution.patch.PatchChangeKind;
import dev.infinityagent.execution.patch.PatchFileMutation;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * 解析 Codex apply_patch 使用的 Begin/Update/Add/Delete Patch 文本。
 *
 * <p>解析器只读取工作区并计算确定的新内容，不执行写入。所有旧内容都以 SHA-256
 * 绑定到请求，Worker 写入前必须重新读取并比对，关闭解析与使用之间的竞态窗口。</p>
 */
public final class CodexPatchParser {
    private static final String BEGIN = "*** Begin Patch";
    private static final String END = "*** End Patch";
    private static final String ADD = "*** Add File: ";
    private static final String UPDATE = "*** Update File: ";
    private static final String DELETE = "*** Delete File: ";
    private static final String MOVE = "*** Move to: ";
    private static final int MAX_PATCH_CHARS = 4 * 1024 * 1024;
    private static final long MAX_SOURCE_FILE_BYTES = 8L * 1024 * 1024;

    private final PatchPathGuard pathGuard;

    /** 创建使用默认路径安全规则的解析器。 */
    public CodexPatchParser() {
        this(new PatchPathGuard());
    }

    /**
     * 创建使用指定路径校验器的解析器。
     *
     * @param pathGuard 补丁路径校验器
     */
    public CodexPatchParser(PatchPathGuard pathGuard) {
        this.pathGuard = Objects.requireNonNull(pathGuard, "pathGuard 不能为空");
    }

    /**
     * 解析补丁并根据当前工作区内容计算精确变化。
     *
     * @param patch 模型生成的 Patch 原文
     * @param workspace 可信工作区
     * @return 已验证补丁
     */
    public ParsedPatch parse(String patch, WorkspaceDescriptor workspace) {
        Objects.requireNonNull(patch, "patch 不能为空");
        Objects.requireNonNull(workspace, "workspace 不能为空");
        if (patch.length() > MAX_PATCH_CHARS) {
            throw new IllegalArgumentException("补丁超过最大字符预算");
        }
        String normalized = patch.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>(List.of(normalized.split("\n", -1)));
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        if (lines.size() < 2 || !BEGIN.equals(lines.get(0)) || !END.equals(lines.get(lines.size() - 1))) {
            throw new IllegalArgumentException("补丁必须由 *** Begin Patch 和 *** End Patch 包围");
        }

        List<PatchFileMutation> mutations = new ArrayList<>();
        int index = 1;
        while (index < lines.size() - 1) {
            String header = lines.get(index++);
            int bodyStart = index;
            while (index < lines.size() - 1 && !isFileHeader(lines.get(index))) {
                index++;
            }
            List<String> body = new ArrayList<>(lines.subList(bodyStart, index));
            if (header.startsWith(ADD)) {
                mutations.add(parseAdd(header.substring(ADD.length()), body, workspace));
            } else if (header.startsWith(DELETE)) {
                mutations.add(parseDelete(header.substring(DELETE.length()), body, workspace));
            } else if (header.startsWith(UPDATE)) {
                mutations.add(parseUpdate(header.substring(UPDATE.length()), body, workspace));
            } else {
                throw new IllegalArgumentException("未知补丁段：" + safeHeader(header));
            }
        }
        return new ParsedPatch(sha256(normalized), mutations);
    }

    /**
     * 解析新增文件，正文每一行都必须使用加号前缀。
     */
    private PatchFileMutation parseAdd(
            String rawPath,
            List<String> body,
            WorkspaceDescriptor workspace
    ) {
        Path target = pathGuard.resolve(workspace, rawPath);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("新增文件已经存在：" + display(workspace, target));
        }
        List<String> content = new ArrayList<>();
        for (String line : body) {
            if (!line.startsWith("+")) {
                throw new IllegalArgumentException("新增文件正文每行必须使用 + 前缀");
            }
            content.add(line.substring(1));
        }
        String replacement = content.isEmpty() ? "" : String.join("\n", content) + "\n";
        return new PatchFileMutation(
                PatchChangeKind.ADD,
                display(workspace, target),
                null,
                null,
                "",
                replacement
        );
    }

    /**
     * 解析删除文件，并绑定当前文件哈希。
     */
    private PatchFileMutation parseDelete(
            String rawPath,
            List<String> body,
            WorkspaceDescriptor workspace
    ) {
        if (!body.isEmpty()) {
            throw new IllegalArgumentException("删除文件段不能包含正文");
        }
        Path target = requireRegularFile(pathGuard.resolve(workspace, rawPath));
        String original = readUtf8(target);
        return new PatchFileMutation(
                PatchChangeKind.DELETE,
                display(workspace, target),
                null,
                sha256(original),
                original,
                ""
        );
    }

    /**
     * 解析更新或移动文件，并按上下文块精确替换旧内容。
     */
    private PatchFileMutation parseUpdate(
            String rawPath,
            List<String> body,
            WorkspaceDescriptor workspace
    ) {
        Path source = requireRegularFile(pathGuard.resolve(workspace, rawPath));
        String destination = null;
        if (!body.isEmpty() && body.get(0).startsWith(MOVE)) {
            Path target = pathGuard.resolve(workspace, body.remove(0).substring(MOVE.length()));
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("移动目标已经存在：" + display(workspace, target));
            }
            destination = display(workspace, target);
        }
        String original = readUtf8(source);
        String replacement = applyHunks(original, body);
        PatchChangeKind kind = destination == null ? PatchChangeKind.UPDATE : PatchChangeKind.MOVE;
        return new PatchFileMutation(
                kind,
                display(workspace, source),
                destination,
                sha256(original),
                original,
                replacement
        );
    }

    /**
     * 按 Patch 中的上下文与删除行定位原内容，并生成替换后的完整文本。
     */
    private static String applyHunks(String original, List<String> body) {
        List<String> result = splitContent(original);
        boolean trailingNewline = original.endsWith("\n");
        int cursor = 0;
        int index = 0;
        while (index < body.size()) {
            String hunkHeader = body.get(index++);
            if (!hunkHeader.startsWith("@@")) {
                throw new IllegalArgumentException("更新文件的每个变化块必须以 @@ 开始");
            }
            String anchor = hunkHeader.substring(2).trim();
            if (!anchor.isEmpty()) {
                int anchorPosition = indexOfLine(result, anchor, cursor);
                if (anchorPosition < 0) {
                    throw new IllegalArgumentException("无法定位补丁上下文锚点");
                }
                cursor = anchorPosition;
            }

            List<String> before = new ArrayList<>();
            List<String> after = new ArrayList<>();
            while (index < body.size() && !body.get(index).startsWith("@@")) {
                String line = body.get(index++);
                if ("*** End of File".equals(line)) {
                    trailingNewline = false;
                    continue;
                }
                if (line.isEmpty()) {
                    throw new IllegalArgumentException("补丁空行必须携带空格、+ 或 - 前缀");
                }
                char prefix = line.charAt(0);
                String value = line.substring(1);
                if (prefix == ' ' || prefix == '-') {
                    before.add(value);
                }
                if (prefix == ' ' || prefix == '+') {
                    after.add(value);
                }
                if (prefix != ' ' && prefix != '-' && prefix != '+') {
                    throw new IllegalArgumentException("补丁变化行必须使用空格、+ 或 - 前缀");
                }
            }
            int position = indexOfSequence(result, before, cursor);
            if (position < 0) {
                throw new IllegalArgumentException("补丁上下文与当前文件内容不匹配");
            }
            for (int removed = 0; removed < before.size(); removed++) {
                result.remove(position);
            }
            result.addAll(position, after);
            cursor = position + after.size();
        }
        String joined = String.join("\n", result);
        return trailingNewline && !result.isEmpty() ? joined + "\n" : joined;
    }

    /** 判断一行是否开始新的文件变化段。 */
    private static boolean isFileHeader(String line) {
        return line.startsWith(ADD) || line.startsWith(UPDATE) || line.startsWith(DELETE);
    }

    /** 把文本拆成不含末尾换行占位的逻辑行。 */
    private static List<String> splitContent(String content) {
        List<String> lines = new ArrayList<>(List.of(content.split("\n", -1)));
        if (content.endsWith("\n") && !lines.isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    /** 从游标开始查找单行锚点。 */
    private static int indexOfLine(List<String> lines, String value, int start) {
        for (int index = Math.max(0, start); index < lines.size(); index++) {
            if (lines.get(index).equals(value)) {
                return index;
            }
        }
        return -1;
    }

    /** 从游标开始查找连续上下文序列。 */
    private static int indexOfSequence(List<String> lines, List<String> sequence, int start) {
        if (sequence.isEmpty()) {
            return Math.min(Math.max(0, start), lines.size());
        }
        for (int index = Math.max(0, start); index + sequence.size() <= lines.size(); index++) {
            if (lines.subList(index, index + sequence.size()).equals(sequence)) {
                return index;
            }
        }
        return -1;
    }

    /** 要求补丁旧路径是普通文件。 */
    private static Path requireRegularFile(Path path) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("补丁源文件不存在或不是普通文件");
        }
        return path;
    }

    /** 使用严格 UTF-8 和文件大小预算读取旧内容。 */
    private static String readUtf8(Path path) {
        try {
            if (Files.size(path) > MAX_SOURCE_FILE_BYTES) {
                throw new IllegalArgumentException("补丁源文件超过大小预算");
            }
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalArgumentException("读取补丁源文件失败：" + failure.getClass().getSimpleName(), failure);
        }
    }

    /** 返回不泄露宿主机路径的工作目录相对路径。 */
    private static String display(WorkspaceDescriptor workspace, Path path) {
        return workspace.currentDirectory().relativize(path).toString().replace('\\', '/');
    }

    /** 计算 UTF-8 文本 SHA-256。 */
    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK 缺少 SHA-256", impossible);
        }
    }

    /** 限制错误中展示的补丁头长度。 */
    private static String safeHeader(String value) {
        return value.length() <= 120 ? value : value.substring(0, 120) + "...";
    }
}
