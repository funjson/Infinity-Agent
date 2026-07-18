package dev.infinityagent.workspace.context;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 为工作区上下文提供不依赖 Runtime 模块的稳定 SHA-256 指纹。
 */
public final class WorkspaceHashing {
    /**
     * 禁止创建纯静态工具类实例。
     */
    private WorkspaceHashing() {
    }

    /**
     * 计算 UTF-8 文本的十六进制 SHA-256 指纹。
     *
     * @param value 待计算文本
     * @return 六十四字符十六进制指纹
     */
    public static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", impossible);
        }
    }
}
