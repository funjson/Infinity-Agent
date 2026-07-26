package dev.infinityagent.worker.sandbox;

import dev.infinityagent.execution.ExecutionGatewayException;
import dev.infinityagent.execution.model.ExecutionFailureKind;
import dev.infinityagent.execution.sandbox.SandboxProfile;
import dev.infinityagent.worker.config.WorkerProperties;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 保存 Worker 本地可信 Sandbox Profile，并拒绝调用方提升任何字段。
 */
public final class TrustedSandboxProfiles {
    private final Map<String, SandboxProfile> profiles;

    /**
     * 把配置映射转换为不可变 Profile。
     *
     * @param configuredProfiles 管理员配置
     */
    public TrustedSandboxProfiles(Map<String, WorkerProperties.Sandbox> configuredProfiles) {
        Objects.requireNonNull(configuredProfiles, "configuredProfiles 不能为空");
        Map<String, SandboxProfile> values = new LinkedHashMap<>();
        configuredProfiles.forEach((id, value) -> values.put(id, value.toProfile(id)));
        profiles = Map.copyOf(values);
    }

    /**
     * 要求请求 Profile 与 Worker 本地同名配置指纹完全相同。
     *
     * @param requested 调用方请求配置
     * @return Worker 本地可信配置
     */
    public SandboxProfile verify(SandboxProfile requested) {
        Objects.requireNonNull(requested, "requested 不能为空");
        SandboxProfile trusted = profiles.get(requested.profileId());
        if (trusted == null || !trusted.fingerprint().equals(requested.fingerprint())) {
            throw new ExecutionGatewayException(
                    ExecutionFailureKind.SANDBOX_DENIED,
                    "SANDBOX_PROFILE_MISMATCH",
                    "请求的 Sandbox Profile 未由 Worker 信任"
            );
        }
        return trusted;
    }
}
