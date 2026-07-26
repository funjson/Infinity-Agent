package dev.infinityagent.worker.security;

import dev.infinityagent.worker.config.WorkerProperties;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;

/**
 * 使用常量时间比较校验 Control Plane 到 Worker 的共享认证 Token。
 */
public final class WorkerTokenVerifier {
    private final byte[] expected;

    /** 保存可信配置中的 Token 字节；Token 不得写入日志。 */
    public WorkerTokenVerifier(WorkerProperties properties) {
        Objects.requireNonNull(properties, "properties 不能为空");
        expected = properties.authenticationToken().getBytes(StandardCharsets.UTF_8);
    }

    /** 判断请求 Token 是否匹配。 */
    public boolean matches(String candidate) {
        byte[] supplied = candidate == null ? new byte[0] : candidate.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, supplied);
    }
}
