package dev.infinityagent.runtime.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 提供上下文、工具结构和参数指纹使用的稳定 SHA-256 算法。
 */
public final class Hashing {
    /**
     * 禁止实例化只提供静态哈希能力的工具类。
     */
    private Hashing() {
    }
    /**
     * 计算输入文本的稳定 SHA-256 十六进制摘要。
     */
    public static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
