package dev.infinityagent.tools.execution.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * 为审批绑定计算工具参数指纹，正文只参与哈希且不进入日志。
 */
public final class AuthorizationHashing {
    /** 禁止实例化纯哈希工具类。 */
    private AuthorizationHashing() {
    }

    /**
     * 计算 UTF-8 文本 SHA-256。
     *
     * @param value 原始工具参数
     * @return 小写十六进制摘要
     */
    public static String sha256(String value) {
        Objects.requireNonNull(value, "value 不能为空");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK 缺少 SHA-256", impossible);
        }
    }
}
