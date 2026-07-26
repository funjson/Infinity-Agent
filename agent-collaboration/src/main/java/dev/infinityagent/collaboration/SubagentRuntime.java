package dev.infinityagent.collaboration;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.domain.workspace.WorkspaceRef;

import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * 把子代理控制语义适配到宿主 Agent Runtime，而不让协作模块依赖具体运行时实现。
 */
public interface SubagentRuntime {
    /**
     * 查询父 Agent 的租户和模型等不可变创建上下文。
     *
     * @param threadId 父 Agent Thread
     * @return 创建上下文
     */
    ParentContext parentContext(UUID threadId);

    /**
     * 创建子 Thread，并提交包含任务和受控历史的首个 Turn。
     *
     * @param node 已预留的子代理节点
     * @param initialTask 子任务说明
     * @param fork 历史继承范围
     */
    CompletionStage<Completion> start(
            SubagentNode node,
            String initialTask,
            HistoryFork fork
    );

    /**
     * 把 Mailbox 输入投递到当前 Turn 安全点或下一个 Turn。
     *
     * @param node 目标子代理
     * @param content 输入正文
     * @param triggerTurn 空闲时是否启动新 Turn
     */
    void deliver(SubagentNode node, String content, boolean triggerTurn);

    /**
     * 请求中断目标子代理当前 Turn。
     *
     * @param node 目标子代理
     * @return 存在活动 Turn 并接受中断时返回 {@code true}
     */
    boolean interrupt(SubagentNode node);

    /**
     * 保存父 Agent 的租户、模型与工作区引用。
     *
     * @param tenantRef 认证租户
     * @param modelRef 默认继承模型
     * @param workspaceRef 父工作区
     */
    record ParentContext(
            TenantRef tenantRef,
            ModelRef modelRef,
            WorkspaceRef workspaceRef
    ) {
        /**
         * 校验父 Agent 创建上下文。
         */
        public ParentContext {
            if (tenantRef == null || modelRef == null || workspaceRef == null) {
                throw new IllegalArgumentException("父 Agent 创建上下文不能为空");
            }
        }
    }

    /**
     * 保存子代理一次 Turn 的终态和父代理可消费摘要。
     *
     * @param status 子代理状态
     * @param summary 终态摘要或最终文本
     */
    record Completion(SubagentStatus status, String summary) {
        /**
         * 校验终态和摘要。
         */
        public Completion {
            if (status == null || summary == null) {
                throw new IllegalArgumentException("子代理完成结果不能为空");
            }
        }
    }
}
