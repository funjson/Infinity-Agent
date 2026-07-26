package dev.infinityagent.appserver.protocol;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 描述授权客户端可恢复的一次用户 Turn。
 *
 * <p>用户正文只通过本地协议返回，不写入结构化日志或 Agent Item 通知。</p>
 *
 * @param id Turn 标识
 * @param threadId Thread 标识
 * @param sequence Thread 内序号
 * @param status Turn 状态
 * @param inputKind 输入类型
 * @param userInput 用户正文
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 */
public record TurnView(
        UUID id,
        UUID threadId,
        long sequence,
        String status,
        String inputKind,
        String userInput,
        Instant createdAt,
        Instant updatedAt
) {
    /** 校验 Turn 投影。 */
    public TurnView {
        Objects.requireNonNull(id, "id 不能为空");
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(status, "status 不能为空");
        Objects.requireNonNull(inputKind, "inputKind 不能为空");
        Objects.requireNonNull(userInput, "userInput 不能为空");
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
        Objects.requireNonNull(updatedAt, "updatedAt 不能为空");
        if (sequence < 1) {
            throw new IllegalArgumentException("sequence 必须为正数");
        }
    }
}
