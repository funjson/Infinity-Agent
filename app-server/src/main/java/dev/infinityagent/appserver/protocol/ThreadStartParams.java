package dev.infinityagent.appserver.protocol;

/**
 * 描述创建 Thread 所需的模型和逻辑工作区。
 *
 * @param providerId 模型供应商标识
 * @param modelId 模型标识
 * @param workspaceId 已登记工作区标识
 * @param workingDirectory 工作区内相对目录
 */
public record ThreadStartParams(
        String providerId,
        String modelId,
        String workspaceId,
        String workingDirectory
) {
}
