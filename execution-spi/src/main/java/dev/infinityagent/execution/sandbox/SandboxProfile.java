package dev.infinityagent.execution.sandbox;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 描述一次容器执行不可提升的资源和能力边界。
 *
 * <p>Docker 是 Infinity 的工程适配；该对象对应 Codex 中独立于 Approval 的
 * Sandbox Policy。调用获得用户批准后也不能扩大这里声明的能力。</p>
 */
public record SandboxProfile(
        String profileId,
        String containerImage,
        int runAsUserId,
        int runAsGroupId,
        boolean workspaceWritable,
        boolean rootFilesystemReadOnly,
        NetworkPolicy networkPolicy,
        int pidLimit,
        long memoryBytes,
        double cpuLimit,
        long temporaryStorageBytes,
        long maximumInputBytes,
        long maximumOutputBytes,
        Set<String> allowedEnvironmentVariables
) {
    private static final String IMMUTABLE_IMAGE_PATTERN =
            "(?:[A-Za-z0-9._/:-]+@)?sha256:[0-9a-fA-F]{64}";

    /**
     * 规范化资源约束和环境变量白名单。
     */
    public SandboxProfile {
        profileId = requireText(profileId, "profileId");
        containerImage = requireText(containerImage, "containerImage");
        if (!containerImage.matches(IMMUTABLE_IMAGE_PATTERN)) {
            throw new IllegalArgumentException("containerImage 必须是不可变 sha256 镜像摘要或镜像 ID");
        }
        if (runAsUserId < 1 || runAsGroupId < 1) {
            throw new IllegalArgumentException("容器 UID/GID 必须是非 root 正整数");
        }
        Objects.requireNonNull(networkPolicy, "networkPolicy 不能为空");
        if (pidLimit < 1 || memoryBytes < 16 * 1024 * 1024L || cpuLimit <= 0.0d
                || temporaryStorageBytes < 1024 * 1024L || maximumInputBytes < 1L
                || maximumOutputBytes < 1024L) {
            throw new IllegalArgumentException("沙箱资源限制必须为有效正值");
        }
        Objects.requireNonNull(allowedEnvironmentVariables, "环境变量白名单不能为空");
        TreeSet<String> normalized = new TreeSet<>();
        for (String name : allowedEnvironmentVariables) {
            String value = requireText(name, "environmentVariable");
            if (!value.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException("环境变量名称格式非法：" + value);
            }
            normalized.add(value);
        }
        allowedEnvironmentVariables = Set.copyOf(normalized);
    }

    /**
     * 计算稳定配置指纹，供审批绑定、Worker 幂等校验和恢复对账使用。
     *
     * @return 小写十六进制 SHA-256
     */
    public String fingerprint() {
        String canonical = profileId + '\n' + containerImage + '\n' + runAsUserId + '\n'
                + runAsGroupId + '\n' + workspaceWritable + '\n'
                + rootFilesystemReadOnly + '\n' + networkPolicy + '\n' + pidLimit + '\n'
                + memoryBytes + '\n' + cpuLimit + '\n' + temporaryStorageBytes + '\n'
                + maximumInputBytes + '\n' + maximumOutputBytes + '\n'
                + String.join("\n", new TreeSet<>(allowedEnvironmentVariables));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK 缺少 SHA-256", impossible);
        }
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
