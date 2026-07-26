package dev.infinityagent.execution.patch;

import java.util.Objects;

/**
 * 保存已经由 Apply Patch Harness 解析出的确定文件变化。
 *
 * <p>Worker 必须再次校验 expectedOriginalSha256，避免解析后到执行前工作区发生变化。
 * 旧内容和新内容属于执行载荷，禁止写入结构化日志。</p>
 */
public record PatchFileMutation(
        PatchChangeKind kind,
        String path,
        String destinationPath,
        String expectedOriginalSha256,
        String originalContent,
        String replacementContent
) {
    /**
     * 校验变化类别、相对路径、内容和原始文件指纹之间的一致性。
     */
    public PatchFileMutation {
        Objects.requireNonNull(kind, "kind 不能为空");
        path = requireRelative(path, "path");
        destinationPath = destinationPath == null ? null : requireRelative(destinationPath, "destinationPath");
        expectedOriginalSha256 = expectedOriginalSha256 == null ? null
                : requireText(expectedOriginalSha256, "expectedOriginalSha256");
        originalContent = originalContent == null ? "" : originalContent;
        replacementContent = replacementContent == null ? "" : replacementContent;
        if (kind == PatchChangeKind.ADD && expectedOriginalSha256 != null) {
            throw new IllegalArgumentException("新增文件不能携带原文件指纹");
        }
        if (kind != PatchChangeKind.ADD && expectedOriginalSha256 == null) {
            throw new IllegalArgumentException("已有文件变化必须携带原文件指纹");
        }
        if (kind == PatchChangeKind.MOVE && destinationPath == null) {
            throw new IllegalArgumentException("移动文件必须提供 destinationPath");
        }
        if (kind != PatchChangeKind.MOVE && destinationPath != null) {
            throw new IllegalArgumentException("非移动变化不能提供 destinationPath");
        }
    }

    /**
     * 返回变化最终写入的相对路径。
     *
     * @return 移动目标或原路径
     */
    public String effectivePath() {
        return destinationPath == null ? path : destinationPath;
    }

    /**
     * 校验路径保持为不含父目录跳转的正斜杠相对路径。
     */
    private static String requireRelative(String value, String field) {
        String normalized = requireText(value, field).replace('\\', '/');
        if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException(field + " 必须是相对路径");
        }
        for (String segment : normalized.split("/")) {
            if (segment.isBlank() || ".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException(field + " 包含非法路径段");
            }
        }
        return normalized;
    }

    /**
     * 校验文本值非空并去除首尾空白。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
