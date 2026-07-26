package dev.infinityagent.appserver.spi;

import dev.infinityagent.appserver.protocol.AgentItemView;
import dev.infinityagent.appserver.protocol.ApprovalDecisionParams;
import dev.infinityagent.appserver.protocol.ApprovalView;
import dev.infinityagent.appserver.protocol.ModelView;
import dev.infinityagent.appserver.protocol.SubmissionView;
import dev.infinityagent.appserver.protocol.ThreadStartParams;
import dev.infinityagent.appserver.protocol.ThreadView;
import dev.infinityagent.appserver.protocol.TurnInterruptParams;
import dev.infinityagent.appserver.protocol.TurnStartParams;
import dev.infinityagent.appserver.protocol.TurnSteerParams;
import dev.infinityagent.appserver.protocol.TurnView;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 定义 App Server 可以调用的控制面应用服务。
 *
 * <p>协议模块只依赖该端口，不直接访问 Runtime Store。实现必须保留租户校验、状态围栏和审批事务。</p>
 */
public interface AppServerBackend {
    /** 返回当前节点已经启用的脱敏模型目录。 */
    List<ModelView> listModels();

    /** 创建并持久化一个 Thread。 */
    ThreadView startThread(ThreadStartParams params);

    /** 读取一个 Thread。 */
    ThreadView readThread(UUID threadId);

    /** 按最近活动顺序列出有界 Thread 集合。 */
    List<ThreadView> listThreads(int limit);

    /** 按创建顺序读取一个 Thread 的最近 Turn。 */
    List<TurnView> listTurns(UUID threadId, int limit);

    /** 从排他游标之后读取持久化 Item。 */
    List<AgentItemView> listItems(UUID threadId, long afterExclusive, int limit);

    /** 读取 Thread 最近的持久化 Item。 */
    List<AgentItemView> listRecentItems(UUID threadId, int limit);

    /** 启动普通 Turn。 */
    SubmissionView startTurn(TurnStartParams params);

    /** 向活动 Turn 注入 Steer。 */
    SubmissionView steerTurn(TurnSteerParams params);

    /** 中断客户端指定的活动 Turn。 */
    boolean interruptTurn(TurnInterruptParams params);

    /** 查询尚可展示的审批请求。 */
    Optional<ApprovalView> findApproval(UUID requestId);

    /** 提交审批回答，并返回最终决定状态摘要。 */
    Object decideApproval(
            UUID requestId,
            int expectedTaskAttempt,
            ApprovalDecisionParams decision
    );
}
