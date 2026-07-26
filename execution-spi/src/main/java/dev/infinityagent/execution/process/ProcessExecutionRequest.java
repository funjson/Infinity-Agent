package dev.infinityagent.execution.process;

import dev.infinityagent.execution.model.ExecutionIdentity;
import dev.infinityagent.execution.model.ExecutionKind;
import dev.infinityagent.execution.model.ExecutionRequest;
import dev.infinityagent.execution.sandbox.SandboxProfile;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 描述不经过 Shell 解释器的结构化进程执行请求。
 */
public record ProcessExecutionRequest(
        ExecutionIdentity identity,
        String workspaceId,
        String workingDirectory,
        SandboxProfile sandboxProfile,
        Duration timeout,
        String program,
        List<String> arguments,
        Map<String, String> environment,
        byte[] standardInput
) implements ExecutionRequest {
    /**
     * 校验命令、相对目录、环境变量和输入数据。
     */
    public ProcessExecutionRequest {
        Objects.requireNonNull(identity, "identity 不能为空");
        workspaceId = requireText(workspaceId, "workspaceId");
        workingDirectory = normalizeRelative(workingDirectory);
        Objects.requireNonNull(sandboxProfile, "sandboxProfile 不能为空");
        Objects.requireNonNull(timeout, "timeout 不能为空");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout 必须为正数");
        }
        program = requireText(program, "program");
        Objects.requireNonNull(arguments, "arguments 不能为空");
        arguments = List.copyOf(arguments);
        Objects.requireNonNull(environment, "environment 不能为空");
        environment = Map.copyOf(environment);
        for (Map.Entry<String, String> entry : environment.entrySet()) {
            String name = entry.getKey();
            if (!sandboxProfile.allowedEnvironmentVariables().contains(name)) {
                throw new IllegalArgumentException("环境变量未被沙箱配置允许：" + name);
            }
            if (entry.getValue().contains("\r") || entry.getValue().contains("\n")) {
                throw new IllegalArgumentException("环境变量值不能包含换行符");
            }
        }
        standardInput = standardInput == null ? new byte[0] : standardInput.clone();
        if (standardInput.length > sandboxProfile.maximumInputBytes()) {
            throw new IllegalArgumentException("standardInput 超过 Sandbox Profile 输入上限");
        }
    }

    /** @return 进程执行类别 */
    @Override
    public ExecutionKind kind() {
        return ExecutionKind.PROCESS;
    }

    /** @return 防止调用方修改请求内容的标准输入副本 */
    public byte[] standardInput() {
        return standardInput.clone();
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
