package dev.infinityagent.controlplane.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

/**
 * 绑定子代理总量、深度、并发和受信任 Worktree 根目录。
 *
 * @param enabled 是否注册协作工具
 * @param maximumAgents 根树最大子代理总数
 * @param maximumDepth 最大嵌套深度
 * @param maximumConcurrent 根树最大并发子代理执行数
 * @param worktreeRoot 控制面管理的 Worktree 根目录
 */
@ConfigurationProperties("infinity.agent.collaboration")
public record InfinityCollaborationProperties(
        boolean enabled,
        int maximumAgents,
        int maximumDepth,
        int maximumConcurrent,
        Path worktreeRoot
) {
    /**
     * 填充安全默认值并校验容量限制。
     */
    public InfinityCollaborationProperties {
        maximumAgents = maximumAgents == 0 ? 16 : maximumAgents;
        maximumDepth = maximumDepth == 0 ? 3 : maximumDepth;
        maximumConcurrent = maximumConcurrent == 0 ? 4 : maximumConcurrent;
        if (maximumAgents < 1 || maximumDepth < 1 || maximumConcurrent < 1) {
            throw new IllegalArgumentException("子代理容量限制必须为正数");
        }
        worktreeRoot = worktreeRoot == null
                ? Path.of(".infinity-agent", "worktrees")
                : worktreeRoot;
    }
}
