package dev.infinityagent.appserver.protocol;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示由持久化 Agent Item 投影出的客户端权威完成事件。
 *
 * <p>该对象不承载模型原始上下文、工具参数或工具输出正文。客户端以 sequence 去重并推进恢复游标。</p>
 *
 * @param sequence Thread 内持久化序号
 * @param itemId 公开 Item 标识
 * @param threadId Thread 标识
 * @param turnId Turn 标识
 * @param taskId 可选 Task 标识
 * @param stepId 可选 Step 标识
 * @param type Item 类型
 * @param payload 已脱敏载荷
 * @param createdAt 创建时间
 */
public record AgentItemView(
        long sequence,
        UUID itemId,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        UUID stepId,
        String type,
        String payload,
        Instant createdAt
) {
    /** 校验权威 Item 的游标和关联字段。 */
    public AgentItemView {
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence 不能为负数");
        }
        Objects.requireNonNull(itemId, "itemId 不能为空");
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(type, "type 不能为空");
        Objects.requireNonNull(payload, "payload 不能为空");
        Objects.requireNonNull(createdAt, "createdAt 不能为空");
    }
}
