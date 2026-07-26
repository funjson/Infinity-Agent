package dev.infinityagent.sandbox.docker;

import java.time.Duration;
import java.util.Objects;

/**
 * 保存 Worker 部署侧可信 Docker 参数。
 *
 * <p>这些值由管理员配置，不能来自模型工具参数。</p>
 */
public record DockerSandboxConfig(
        String workerId,
        String dockerBinary,
        String patchEntrypoint,
        String allowlistNetworkName,
        Duration controlTimeout,
        Duration ioDrainTimeout,
        int maximumRetainedTerminalExecutions,
        int workspaceProtectionMaxEntries,
        int workspaceProtectionMaxDepth,
        int workspaceProtectionMaxPaths
) {
    /**
     * 校验 Worker 标识、固定命令和控制超时。
     */
    public DockerSandboxConfig {
        workerId = requireText(workerId, "workerId");
        dockerBinary = requireText(dockerBinary, "dockerBinary");
        patchEntrypoint = requireText(patchEntrypoint, "patchEntrypoint");
        allowlistNetworkName = allowlistNetworkName == null ? "" : allowlistNetworkName.trim();
        Objects.requireNonNull(controlTimeout, "controlTimeout 不能为空");
        Objects.requireNonNull(ioDrainTimeout, "ioDrainTimeout 不能为空");
        if (controlTimeout.isNegative() || controlTimeout.isZero()
                || ioDrainTimeout.isNegative() || ioDrainTimeout.isZero()) {
            throw new IllegalArgumentException("Docker 控制和 I/O 排空超时必须为正数");
        }
        if (maximumRetainedTerminalExecutions < 1
                || workspaceProtectionMaxEntries < 1
                || workspaceProtectionMaxDepth < 1
                || workspaceProtectionMaxPaths < 1) {
            throw new IllegalArgumentException("终态保留窗口和工作区保护预算必须为正数");
        }
    }

    /**
     * 创建默认关闭网络的本地 Worker 配置。
     *
     * @param workerId Worker 标识
     * @return 默认配置
     */
    public static DockerSandboxConfig defaults(String workerId) {
        return new DockerSandboxConfig(
                workerId,
                "docker",
                "/opt/infinity/bin/infinity-sandbox-patch",
                "",
                Duration.ofSeconds(10),
                Duration.ofSeconds(5),
                10_000,
                50_000,
                64,
                512
        );
    }

    /** 校验文本值。 */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
