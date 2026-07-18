package dev.infinityagent.workspace.path;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/**
 * 定义默认禁止读取的仓库元数据目录和常见凭证文件。
 *
 * <p>该策略只缩小模型可见范围，不承担操作系统级沙箱职责。后续写工具仍必须进入
 * 独立执行 Worker。</p>
 */
public final class WorkspacePathPolicy {
    private static final Set<String> DENIED_SEGMENTS = Set.of(
            ".git",
            ".ssh",
            ".aws",
            ".kube",
            ".gnupg",
            ".infinity-agent"
    );
    private static final Set<String> DENIED_FILENAMES = Set.of(
            "id_rsa",
            "id_ed25519",
            "credentials",
            "credentials.json",
            "service-account.json"
    );

    /**
     * 创建默认工作区路径策略。
     */
    public WorkspacePathPolicy() {
    }

    /**
     * 判断相对路径是否命中仓库元数据或凭证拒绝规则。
     *
     * @param relativePath 相对于工作区根目录的路径
     * @return 应拒绝时返回 {@code true}
     */
    public boolean isDenied(Path relativePath) {
        for (Path segment : relativePath) {
            String value = segment.toString().toLowerCase(Locale.ROOT);
            if (DENIED_SEGMENTS.contains(value)) {
                return true;
            }
        }
        Path fileNamePath = relativePath.getFileName();
        if (fileNamePath == null) {
            return false;
        }
        String fileName = fileNamePath.toString().toLowerCase(Locale.ROOT);
        if (DENIED_FILENAMES.contains(fileName)
                || fileName.endsWith(".pem")
                || fileName.endsWith(".key")) {
            return true;
        }
        if (".env".equals(fileName)) {
            return true;
        }
        if (fileName.startsWith(".env.")) {
            return !fileName.equals(".env.example")
                    && !fileName.equals(".env.sample")
                    && !fileName.equals(".env.template");
        }
        return false;
    }
}
