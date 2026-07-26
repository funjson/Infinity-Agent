package dev.infinityagent.worker.config;

import dev.infinityagent.execution.sandbox.NetworkPolicy;
import dev.infinityagent.execution.sandbox.SandboxProfile;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 绑定独立 Worker 的身份、认证、工作区和可信 Sandbox Profile。
 */
@ConfigurationProperties("infinity.worker")
public record WorkerProperties(
        String workerId,
        String authenticationToken,
        String dockerBinary,
        String patchEntrypoint,
        String allowlistNetworkName,
        Duration controlTimeout,
        Duration ioDrainTimeout,
        int maximumRetainedTerminalExecutions,
        int workspaceProtectionMaxEntries,
        int workspaceProtectionMaxDepth,
        int workspaceProtectionMaxPaths,
        Map<String, Workspace> workspaces,
        Map<String, Sandbox> sandboxProfiles
) {
    /**
     * 校验 Worker 必须显式登记认证 Token、工作区和沙箱配置。
     */
    public WorkerProperties {
        workerId = requireText(workerId, "workerId");
        authenticationToken = requireText(authenticationToken, "authenticationToken");
        if (authenticationToken.length() < 24) {
            throw new IllegalArgumentException("authenticationToken 至少需要 24 个字符");
        }
        dockerBinary = defaultText(dockerBinary, "docker");
        patchEntrypoint = defaultText(patchEntrypoint, "/opt/infinity/bin/infinity-sandbox-patch");
        allowlistNetworkName = allowlistNetworkName == null ? "" : allowlistNetworkName.trim();
        controlTimeout = controlTimeout == null ? Duration.ofSeconds(10) : controlTimeout;
        ioDrainTimeout = ioDrainTimeout == null ? Duration.ofSeconds(5) : ioDrainTimeout;
        if (controlTimeout.isNegative() || controlTimeout.isZero()) {
            throw new IllegalArgumentException("controlTimeout 必须为正数");
        }
        if (ioDrainTimeout.isNegative() || ioDrainTimeout.isZero()) {
            throw new IllegalArgumentException("ioDrainTimeout 必须为正数");
        }
        if (maximumRetainedTerminalExecutions < 1
                || workspaceProtectionMaxEntries < 1
                || workspaceProtectionMaxDepth < 1
                || workspaceProtectionMaxPaths < 1) {
            throw new IllegalArgumentException("执行保留窗口和工作区保护预算必须为正数");
        }
        Objects.requireNonNull(workspaces, "workspaces 不能为空");
        Objects.requireNonNull(sandboxProfiles, "sandboxProfiles 不能为空");
        workspaces = Map.copyOf(workspaces);
        sandboxProfiles = Map.copyOf(sandboxProfiles);
        if (workspaces.isEmpty() || sandboxProfiles.isEmpty()) {
            throw new IllegalArgumentException("Worker 至少需要一个工作区和一个 Sandbox Profile");
        }
    }

    /** 保存一个逻辑工作区的可信宿主机根目录。 */
    public record Workspace(String root) {
        /** 校验根目录配置文本。 */
        public Workspace {
            root = requireText(root, "workspace.root");
        }
    }

    /** 保存一个由 Worker 管理员定义的 Sandbox Profile。 */
    public record Sandbox(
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
        /** 通过转换为领域对象复用全部资源约束校验。 */
        public Sandbox {
            Objects.requireNonNull(networkPolicy, "networkPolicy 不能为空");
            Objects.requireNonNull(allowedEnvironmentVariables, "allowedEnvironmentVariables 不能为空");
        }

        /**
         * 转换为不可变执行层 Sandbox Profile。
         *
         * @param profileId 配置映射键
         * @return 可信配置
         */
        public SandboxProfile toProfile(String profileId) {
            return new SandboxProfile(
                    profileId,
                    containerImage,
                    runAsUserId,
                    runAsGroupId,
                    workspaceWritable,
                    rootFilesystemReadOnly,
                    networkPolicy,
                    pidLimit,
                    memoryBytes,
                    cpuLimit,
                    temporaryStorageBytes,
                    maximumInputBytes,
                    maximumOutputBytes,
                    allowedEnvironmentVariables
            );
        }
    }

    /** 校验必填文本。 */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }

    /** 返回非空配置或默认值。 */
    private static String defaultText(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }
}
