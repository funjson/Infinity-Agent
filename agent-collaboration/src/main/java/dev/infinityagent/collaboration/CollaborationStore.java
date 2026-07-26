package dev.infinityagent.collaboration;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 定义子代理树、根级容量和 Mailbox 的持久化原子边界。
 */
public interface CollaborationStore {
    /**
     * 原子预留子代理路径和总量槽位。
     *
     * @param node 待创建子代理
     * @param maximumAgents 根树允许的子代理总数
     * @param maximumDepth 最大嵌套深度
     * @return 预留成功时返回 {@code true}
     */
    boolean reserve(SubagentNode node, int maximumAgents, int maximumDepth);

    /**
     * 按 Thread 标识查询子代理。
     *
     * @param threadId 子代理 Thread
     * @return 子代理节点
     */
    Optional<SubagentNode> find(UUID threadId);

    /**
     * 返回全部已持久化子代理节点，供控制面启动时恢复动态工作区注册。
     *
     * <p>该查询不承担模型侧的 {@code list_agents} 语义；模型侧查询仍必须限定根任务树，
     * 防止跨树观察。</p>
     *
     * @return 按创建时间和规范路径稳定排序的子代理节点
     */
    List<SubagentNode> listAll();

    /**
     * 按规范路径或 Agent 标识解析根树中的目标。
     *
     * @param rootThreadId 根 Agent Thread
     * @param target Agent UUID 文本或规范路径
     * @return 解析后的子代理
     */
    Optional<SubagentNode> resolve(UUID rootThreadId, String target);

    /**
     * 查询根树中符合路径前缀的子代理，并按路径稳定排序。
     *
     * @param rootThreadId 根 Agent Thread
     * @param pathPrefix 可选规范路径前缀
     * @return 子代理快照
     */
    List<SubagentNode> list(UUID rootThreadId, String pathPrefix);

    /**
     * 使用允许源状态集合原子更新子代理状态。
     *
     * @param threadId 子代理 Thread
     * @param expected 允许源状态
     * @param target 目标状态
     * @param now 更新时间
     * @return 竞争成功时返回 {@code true}
     */
    boolean transition(
            UUID threadId,
            Set<SubagentStatus> expected,
            SubagentStatus target,
            Instant now
    );

    /**
     * 为根树原子申请一个正在执行的子代理许可。
     *
     * @param rootThreadId 根 Agent Thread
     * @param threadId 子代理 Thread
     * @param maximumConcurrent 最大并发执行数
     * @return 获得许可或已经持有时返回 {@code true}
     */
    boolean tryAcquireExecution(UUID rootThreadId, UUID threadId, int maximumConcurrent);

    /**
     * 释放子代理执行许可；重复释放保持幂等。
     *
     * @param rootThreadId 根 Agent Thread
     * @param threadId 子代理 Thread
     */
    void releaseExecution(UUID rootThreadId, UUID threadId);

    /**
     * 追加一条带公开幂等标识的 Mailbox 消息。
     *
     * @param entry 未分配序号的消息，sequence 必须传零
     * @return 已持久化消息
     */
    MailboxEntry append(MailboxEntry entry);

    /**
     * 查询目标 Agent 指定游标之后的 Mailbox 更新。
     *
     * @param targetThreadId 目标 Agent Thread
     * @param afterSequence 已观察序号
     * @return 严格递增的更新
     */
    List<MailboxEntry> listAfter(UUID targetThreadId, long afterSequence);
}
