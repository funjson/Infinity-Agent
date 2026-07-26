package dev.infinityagent.appserver.protocol;

import java.util.Objects;
import java.util.UUID;

/**
 * 描述客户端可安全展示的 Thread 摘要。
 *
 * @param id Thread 标识
 * @param providerId 模型供应商
 * @param modelId 模型标识
 * @param workspaceId 逻辑工作区标识
 * @param workingDirectory 相对工作目录
 * @param status 当前状态
 * @param version 乐观锁版本
 */
public record ThreadView(
        UUID id,
        String providerId,
        String modelId,
        String workspaceId,
        String workingDirectory,
        String status,
        long version
) {
    /** 校验客户端 Thread 投影的必要字段。 */
    public ThreadView {
        Objects.requireNonNull(id, "id 不能为空");
        Objects.requireNonNull(providerId, "providerId 不能为空");
        Objects.requireNonNull(modelId, "modelId 不能为空");
        Objects.requireNonNull(workspaceId, "workspaceId 不能为空");
        Objects.requireNonNull(workingDirectory, "workingDirectory 不能为空");
        Objects.requireNonNull(status, "status 不能为空");
        if (version < 0) {
            throw new IllegalArgumentException("version 不能为负数");
        }
    }
}
