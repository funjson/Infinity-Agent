package dev.infinityagent.runtime.store;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.turn.TurnInputKind;
import java.time.Instant;
import java.util.Objects;

/**
 * 描述在 Thread Active Turn 边界内原子创建的 Turn、Task 和初始生命周期事件。
 *
 * <p>MySQL 实现会先锁定 Thread，再确认不存在活动任务，最后在同一事务中创建
 * Turn、Task 和两个生命周期 Item。首条 USER Transcript 不在这里写入；Codex 会先把
 * 当前世界状态放入模型历史，再记录本轮用户输入，因此首次模型步骤会在一个事务中按
 * {@code CONTEXT -> USER} 顺序持久化这两类模型可见历史。</p>
 */
public record ActiveTaskCreation(
        AgentTask task,
        TurnInputKind inputKind,
        String userInput,
        ItemWrite userMessageItem,
        ItemWrite taskQueuedItem,
        Instant createdAt
) {
    /** 校验活动任务分配命令的完整性。 */
    public ActiveTaskCreation {
        Objects.requireNonNull(task, "task must not be null");
        Objects.requireNonNull(inputKind, "inputKind must not be null");
        userInput = requireText(userInput, "userInput");
        Objects.requireNonNull(userMessageItem, "userMessageItem must not be null");
        Objects.requireNonNull(taskQueuedItem, "taskQueuedItem must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    /**
     * 创建显式用户输入的兼容命令；公开提交和既有测试默认使用该来源。
     *
     * @param task 新任务
     * @param userInput 用户原始输入
     * @param userMessageItem 用户消息生命周期事件
     * @param taskQueuedItem 任务排队生命周期事件
     * @param createdAt 创建时间
     */
    public ActiveTaskCreation(
            AgentTask task,
            String userInput,
            ItemWrite userMessageItem,
            ItemWrite taskQueuedItem,
            Instant createdAt
    ) {
        this(
                task,
                TurnInputKind.USER,
                userInput,
                userMessageItem,
                taskQueuedItem,
                createdAt
        );
    }

    /** 校验文本非空，并保留用户输入原始空白以外的正文。 */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
