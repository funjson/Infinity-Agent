package dev.infinityagent.runtime.harness;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.runtime.api.RunTurnResult;

/**
 * 在 Turn 错误终态已经持久化后通知可选生命周期扩展。
 *
 * <p>该端口对应 Codex {@code TurnLifecycleContributor.on_turn_error} 的职责。监听器不能反转
 * 已提交的 Task/Turn 终态；Goal 等扩展只能根据稳定错误分类更新自己的持久化状态。</p>
 */
@FunctionalInterface
public interface TurnErrorListener {

    /**
     * 处理已经持久化的 Turn 错误终态。
     *
     * @param task 发生错误的 Task 稳定快照
     * @param result 已持久化的 Turn 终态
     * @param errorKind 不包含敏感正文的稳定错误分类
     */
    void onTurnError(AgentTask task, RunTurnResult result, TurnErrorKind errorKind);

    /**
     * 返回未启用生命周期扩展时使用的空监听器。
     *
     * @return 不产生副作用的监听器
     */
    static TurnErrorListener noop() {
        return (task, result, errorKind) -> {
            // 基础 Runtime 不依赖任何可选 Goal 或产品扩展。
        };
    }
}
