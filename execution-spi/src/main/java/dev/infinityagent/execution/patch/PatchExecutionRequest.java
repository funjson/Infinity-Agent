package dev.infinityagent.execution.patch;

import dev.infinityagent.execution.model.ExecutionIdentity;
import dev.infinityagent.execution.model.ExecutionKind;
import dev.infinityagent.execution.model.ExecutionRequest;
import dev.infinityagent.execution.sandbox.SandboxProfile;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 携带经过可信 Apply Patch Harness 解析的确定文件变化。
 */
public record PatchExecutionRequest(
        ExecutionIdentity identity,
        String workspaceId,
        String workingDirectory,
        SandboxProfile sandboxProfile,
        Duration timeout,
        String sourcePatchSha256,
        List<PatchFileMutation> mutations
) implements ExecutionRequest {
    /**
     * 校验补丁指纹、文件变化和目标路径互不冲突。
     */
    public PatchExecutionRequest {
        Objects.requireNonNull(identity, "identity 不能为空");
        workspaceId = requireText(workspaceId, "workspaceId");
        workingDirectory = normalizeRelative(workingDirectory);
        Objects.requireNonNull(sandboxProfile, "sandboxProfile 不能为空");
        if (!sandboxProfile.workspaceWritable()) {
            throw new IllegalArgumentException("补丁执行需要可写工作区沙箱配置");
        }
        Objects.requireNonNull(timeout, "timeout 不能为空");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout 必须为正数");
        }
        sourcePatchSha256 = requireText(sourcePatchSha256, "sourcePatchSha256");
        Objects.requireNonNull(mutations, "mutations 不能为空");
        mutations = List.copyOf(mutations);
        if (mutations.isEmpty()) {
            throw new IllegalArgumentException("补丁至少需要一个文件变化");
        }
        Set<String> touchedPaths = new HashSet<>();
        for (PatchFileMutation mutation : mutations) {
            if (!touchedPaths.add(mutation.path())) {
                throw new IllegalArgumentException("补丁重复访问路径：" + mutation.path());
            }
            if (mutation.destinationPath() != null && !touchedPaths.add(mutation.destinationPath())) {
                throw new IllegalArgumentException("补丁目标与其他变化冲突：" + mutation.destinationPath());
            }
        }
    }

    /** @return 补丁执行类别 */
    @Override
    public ExecutionKind kind() {
        return ExecutionKind.APPLY_PATCH;
    }

    /**
     * 校验并规范化相对工作目录。
     */
    private static String normalizeRelative(String value) {
        String normalized = value == null || value.isBlank() ? "." : value.trim().replace('\\', '/');
        if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("workingDirectory 必须是相对路径");
        }
        for (String segment : normalized.split("/")) {
            if ("..".equals(segment)) {
                throw new IllegalArgumentException("workingDirectory 不能包含父目录跳转");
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
